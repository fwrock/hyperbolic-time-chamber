#!/usr/bin/env python3
"""Exercise spatial MICRO disruptions in both namespaces using a real engine jar."""

import sys as _contract_sys
from pathlib import Path as _ContractPath
_contract_sys.path.insert(0, str(_ContractPath(__file__).resolve().parent))
from scenario_contracts import is_simulation, read_simulation, write_scenario


import argparse
import copy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys


def read(p):
    value = json.loads(p.read_text())
    return read_simulation(p) if is_simulation(value) else value


def write(p, data):
    if is_simulation(data):
        return write_scenario(p, data)
    p.write_text(json.dumps(data, indent=2) + '\n')


def prepare(generator, root, ns, mode):
    subprocess.run([sys.executable, str(generator), '--output-dir', str(root), '--rows', '2', '--cols', '2',
                    '--num-persons', '1', '--num-cars', '1', '--num-bicycles', '0', '--num-motorcycles', '0',
                    '--num-bus-lines', '0', '--num-subway-lines', '0', '--micro-count', '0',
                    '--num-activities', '2', '--model', ns], check=True, stdout=subprocess.DEVNULL)
    links = read(root / 'data/links_0.json')
    first = next(l for l in links if l['data']['content']['from'] == 1)
    mid = first['data']['content']['to']
    second = next(l for l in links if l['data']['content']['from'] == mid and l['data']['content']['to'] == 4)
    for link in links:
        s = link['data']['content']
        s.update(length=200, speedLimit=36, freeSpeed=36)
    s = first['data']['content']
    s.update(simulationMode='MICRO', lanes=2, microTimeStep=.1, microTicksPerGlobalTick=10,
             microEntry={'enabled': True, 'initialSnapshotTick': 0})
    event = {'id': 'spatial-hazard', 'beginTick': 1, 'endTick': 20, 'closedLanes': [0],
             'fromPositionMeters': 60, 'toPositionMeters': 80}
    if mode in ('block', 'overlap', 'person'):
        event.update(blockPassage=True)
    if mode in ('mobil', 'lc2013'):
        s['laneChanging'] = {'model': 'Mobil' if mode == 'mobil' else 'Lc2013'}
        event['endTick'] = 100
    if mode == 'slow':
        event.update(closedLanes=[], affectedLanes=[0], speedFactor=.3,
                     fromPositionMeters=0, toPositionMeters=180, endTick=100)
    if mode == 'queued-closure':
        event.update(closedLanes=[], closeEntry=True)
        s['microEntry'].pop('initialSnapshotTick')
    if mode == 'person':
        event.update(beginTick=15, endTick=35)
        s['microEntry'].pop('initialSnapshotTick')
    s['disruptions'] = [event]
    write(root / 'data/links_0.json', links)
    city = read(root / 'data/city_map.json')
    for edge in city['edges']:
        edge['label']['length'] = edge['weight'] = 200
        if edge['label']['id'] == first['id']:
            edge['weight'] = 1
    write(root / 'data/city_map.json', city)
    people = read(root / 'data/persons_0.json')
    cars = read(root / 'data/cars_0.json')
    car = cars[0]
    if mode == 'person':
        p = people[0]['data']['content']
        p['originalPlan'] = [
            {'kind': 'Activity', 'activityType': 'home', 'nodeId': 1, 'endTime': {'kind': 'AtTick', 'tick': 10}},
            {'kind': 'PrivateVehicleLeg', 'mode': 'Car', 'vehicle': p['ownedVehicles']['car']},
            {'kind': 'Activity', 'activityType': 'work', 'nodeId': 4, 'endTime': {'kind': 'AtTick', 'tick': 200}}]
        p['disruptionPolicy'] = {'response': 'Reroute', 'reconsiderAfterTicks': 5}
        write(root / 'data/persons_0.json', people)
        ids = [car['id']]
    else:
        write(root / 'data/persons_0.json', [])
        positions = [65] if mode == 'overlap' else [10] if mode in ('mobil', 'lc2013') else [100, 10] if mode == 'block' else [10, 10]
        ids = [car['id'] + i for i in range(len(positions))]
        cars = []
        for i, pos in enumerate(positions):
            c = copy.deepcopy(car)
            c['id'] = ids[i]
            c.get('dependencies', {}).pop('owner', None)
            c['data']['content'].update(startTick=0, scheduleOnTimeManager=True, origin=1, destination=4,
                status='Start', microDepartPosition=pos, microDepartLane=i if mode == 'slow' else 0,
                microDepartSpeed=10 if mode in ('overlap', 'slow') else 5,
                precomputedRoute=[{'linkId': first['id'], 'nodeId': mid}, {'linkId': second['id'], 'nodeId': 4}])
            cars.append(c)
        write(root / 'data/cars_0.json', cars)
    sim = read_simulation(root / 'simulation.json')
    sim.update(endTick=240, duration=240, timeManagerType='discrete-event')
    write_scenario(root / 'simulation.json', sim)
    return root / 'simulation.json', first['id'], ids


def validate(output, mode, first, ids):
    result = read(output / 'result.json')
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    updates = [r['data'] for r in rows if r.get('event_type') == 'micro_update']
    assert updates, 'missing trajectory observations'
    def actor(d):
        return d.get('car_id', d.get('vehicle_id', d.get('actor_id')))
    # Actor identity lives on the outer report envelope in some reporters.
    per = {i: [r['data'] for r in rows if r.get('event_type') == 'micro_update' and
               int(actor(r['data']) or -1) == i] for i in ids}
    if not any(per.values()):
        raise AssertionError(('unknown report actor identity', rows[:2], updates[:2]))
    completed = [r['data'] for r in rows if r.get('event_type') == 'journey_completed']
    if mode != 'person':
        assert len(completed) == len(ids) and all(d['reached_destination'] for d in completed), completed
        expected = [300,390] if mode == 'block' else [335] if mode == 'overlap' else [390]*len(ids)
        assert sorted(d['total_distance'] for d in completed) == sorted(expected), completed
    emergency = [r for r in rows if r.get('event_type') == 'micro_disruption_emergency_braking']
    changes = [r for r in rows if 'lane_change' in r.get('event_type', '') and
               r['data'].get('reason') == 'disruption_avoidance']
    if mode in ('mobil', 'lc2013'):
        assert changes, 'missing obstacle avoidance'
        assert any(d.get('lane', d.get('current_lane')) == 1 for d in updates), updates[:2]
    if mode == 'block':
        upstream = per[ids[1]]
        assert all(d['position'] <= 58.00001 for d in upstream if 2 <= d['tick'] <= 20), upstream
        assert any(d['velocity'] < .01 for d in upstream if 10 <= d['tick'] <= 20), upstream
    if mode == 'overlap':
        assert emergency, 'missing emergency braking report'
        stopped = [d for d in updates if 2 <= d['tick'] <= 20]
        assert stopped and max(d['position'] for d in stopped)-min(d['position'] for d in stopped) < 1e-8
    if mode == 'slow':
        assert any(d['velocity'] <= 3.01 for d in per[ids[0]] if d['tick'] > 5)
        assert all(d['velocity'] >= 9.99 for d in per[ids[1]])
    if mode == 'queued-closure':
        denials = [r for r in rows if r.get('event_type') == 'link_disruption_entry_denied']
        assert len(denials) == 1, denials
        denied_id = int(denials[0]['data']['vehicle_id'])
        assert min(d['tick'] for d in per[denied_id]) > 20
    if mode == 'person':
        done = [r['data'] for r in rows if r['data'].get('event_type') == 'schedule_complete']
        interruptions = [r for r in rows if r.get('event_type') == 'person_journey_interrupted']
        assert len(done) == 1 and done[0]['total_distance'] == 400, done
        assert len(interruptions) == 1, interruptions
    return {'mode': mode, 'passed': True, 'micro_updates': len(updates),
            'avoidance_changes': len(changes), 'emergency_brakes': len(emergency)}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--jar', required=True, type=Path)
    ap.add_argument('--output-root', required=True, type=Path)
    ap.add_argument('--base-port', type=int, default=35700)
    ap.add_argument('--timeout', type=float, default=120)
    ap.add_argument('--namespaces', nargs='+', default=['hybrid', 'mobility'])
    ap.add_argument('--modes', nargs='+', default=['block', 'overlap', 'mobil', 'lc2013', 'slow', 'queued-closure', 'person'])
    a = ap.parse_args()
    root = a.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    scripts = Path(__file__).resolve().parents[2] / 'htc-scenarios/scripts/scenario'
    extra = root / 'runtime.conf'
    extra.write_text('htc.runtime.mode="single-node"\nhtc.mobility.link-owned-exit=true\n'
                     'htc.mobility.micro-delegated-scheduling=false\n'
                     'htc.report-manager.kafka.micro-update-report-every=1\n')
    outcomes = []
    for ns in a.namespaces:
        for mode in a.modes:
            sim, first, ids = prepare(scripts / 'generate_hybrid_scenario.py', root / f'{ns}-{mode}', ns, mode)
            output = root / f'run-{ns}-{mode}'
            subprocess.run([sys.executable, str(scripts / 'run_cluster_validation.py'), '--jar', str(a.jar.resolve()),
                            '--simulation', str(sim), '--output', str(output), '--base-port', str(a.base_port),
                            '--nodes', '1', '--timeout', str(a.timeout), '--extra-config', str(extra)],
                           env=dict(os.environ, HTC_MODEL_NAMESPACE=ns), check=True, stdout=subprocess.DEVNULL)
            outcomes.append(dict(validate(output, mode, first, ids), namespace=ns))
            write(root / 'outcomes.json', {'jar_sha256': hashlib.sha256(a.jar.read_bytes()).hexdigest(), 'outcomes': outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == '__main__':
    main()
