#!/usr/bin/env python3
"""Real single-node HAR retreat: authoritative motion, blocked energy, domain boundaries and exhaustion."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys

teams = runpy.run_path(str(Path(__file__).with_name('validate-har-teams.py')))
write, java = teams['write'], teams['java']

def prepare(root, namespace, mode, jar, generator, env):
    scenario = teams['prepare'](root, namespace, 'runtime-inhibited', jar, generator, env)
    officers_path = root / 'data/har_officers.json'
    officers = json.loads(officers_path.read_text())
    target = {'x': 0.125 if mode == 'boundary' else 0.875, 'y': 0.875}
    near = {'x': target['x'] + 0.25, 'y': target['y']}
    positions = [near] + [{'x': 2.125 + i * 0.25, 'y': 2.875} for i in range(5)]
    for row, position in zip(officers, positions):
        row['data']['content']['originalPlan'][0]['spatial']['points'] = [position]
    write(officers_path, officers)
    teams_path = root / 'data/har_teams.json'
    write(teams_path, [])
    target_path = root / 'data/har_target.json'
    rows = json.loads(target_path.read_text())
    body = rows[0]['data']['content']
    body['originalPlan'][0]['spatial']['points'] = [target]
    runtime = body['civil']['config']['harRuntime']
    runtime.update(initialMode='Retreat', endTick=12, retreat={'speedMetersPerSecond': 0.25},
        individual={'grievance': 0, 'riskAversion': 1, 'neuroticism': 0.5,
                    'initialEnergy': 0 if mode == 'exhausted' else 1.5, 'violenceThreshold': 0.2})
    write(target_path, rows)
    simulation = teams['read_simulation'](scenario)
    if mode == 'occupied':
        blocker_path = root / 'data/retreat_blocker.json'
        blocker = json.loads(json.dumps(body))
        blocker.pop('civil'); blocker.pop('spatialVision')
        blocker['originalPlan'][0]['spatial']['points'] = [{'x': 0.625, 'y': 0.875}]
        write(blocker_path, [{'id': 900005, 'typeActor': f'{namespace}.actor.Person', 'creationType': 'LoadBalancedDistributed',
            'data': {'dataType': f'model.{namespace}.entity.state.PersonState', 'content': blocker}}])
        simulation['actorsDataSources'].append({'id': 'retreat-blocker', 'classType': f'{namespace}.actor.Person',
            'creationType': 'LoadBalancedDistributed', 'loadingStrategy': 'EAGER', 'entityLifecycle': 'STATIC',
            'dataSource': {'sourceType': 'json', 'info': {'path': str(blocker_path)}}})
    teams['write_scenario'](scenario, simulation)
    return scenario

def validate(output, mode):
    result = json.loads((output / 'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label): return [r['data'] for r in rows if r.get('event_type') == label]
    moves, blocked, steps = events('har_retreat_result'), events('har_retreat_blocked'), events('har_runtime_step')
    complete = events('person_schedule_complete')
    assert len(complete) == (8 if mode == 'occupied' else 7) and all(d['tick'] == 25 for d in complete), complete
    assert not events('har_runtime_suspended') and not events('har_capture_confirmed') and not events('person_trip_aborted')
    assert [s['tick'] for s in steps] == list(range(4, 12)), steps
    keys = [(d['tick'], d['motion_id']) for d in moves]
    assert len(keys) == len(set(keys)) and all(d['tick'] == d['issued_tick'] + 1 for d in moves), moves
    energy = 0 if mode == 'exhausted' else 1.5
    distance = 0
    for move in sorted(moves, key=lambda d: d['tick']):
        assert abs(move['energy_before'] - energy) < 1e-8, move
        assert abs(move['seconds'] - move['distance_m'] / 0.25) < 1e-8, move
        energy -= move['seconds']
        distance += move['distance_m']
        assert abs(move['energy'] - energy) < 1e-8, move
        assert move['distance_m'] <= 0.25 + 1e-8, move
    own = next(d for d in complete if str(d['person_id']) == '900002')
    assert abs(own['total_distance'] - distance) < 1e-8, (own, moves)
    if mode == 'free':
        assert len(moves) == 2 and all(d['status'] == 'Holding' for d in moves), moves
        assert abs(distance - 0.5) < 1e-8 and energy == -0.5, moves
        assert [(d['x_m'], d['y_m']) for d in moves] == [(0.625, 0.875), (0.375, 0.875)], moves
        assert any(d['energy'] == -0.5 and d['mode'] == 'Violent' for d in steps), steps
    elif mode == 'occupied':
        assert moves and all(d['status'] == 'Occupied' and d['distance_m'] == 0 and d['energy'] == 1.5 for d in moves), moves
        assert all((d['x_m'], d['y_m']) == (0.875, 0.875) for d in moves), moves
    elif mode == 'boundary':
        assert not moves and blocked and all(d['reason'] == 'DomainBoundary' for d in blocked), (moves, blocked)
        assert all(d['energy'] == 1.5 for d in steps), steps
    else:
        assert not moves and not blocked and all(d['energy'] == 0 for d in steps), (moves, blocked, steps)
    for step in steps:
        paid = sum(d['seconds'] for d in moves if d['tick'] <= step['tick'])
        assert abs(step['energy'] - (0 if mode == 'exhausted' else 1.5) + paid) < 1e-8, (step, moves)
    return dict(passed=True, mode=mode, retreat_replies=len(moves), domain_blocks=len(blocked),
        distance_m=distance, final_energy=energy, runtime_cycles=len(steps), completed_people=len(complete))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output-root', required=True, type=Path)
    parser.add_argument('--base-port', type=int, default=22500)
    args = parser.parse_args()
    root, jar = args.output_root.resolve(), args.jar.resolve()
    root.mkdir(parents=True, exist_ok=False)
    contracts = root / 'contracts'
    env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    os.environ['HTC_CONFIGURATION_SCHEMAS_DIR'] = str(contracts)
    java(jar, 'org.interscity.htc.core.util.scenario.ScenarioContractExport', contracts, env)
    java(jar, 'org.interscity.htc.core.modelbinding.ModelCatalogExport', contracts / 'models', env)
    scripts = Path(__file__).resolve().parents[2] / 'htc-scenarios/scripts/scenario'
    extra = root / 'runtime.conf'
    extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes = []
    for namespace in ('hybrid', 'mobility'):
        for mode in ('free', 'occupied', 'boundary', 'exhausted'):
            name = f'{namespace}-{mode}'
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, jar, scripts / 'generate_hybrid_scenario.py', scoped)
            output = root / f'run-{name}'
            subprocess.run([sys.executable, str(scripts / 'run_cluster_validation.py'), '--jar', str(jar), '--simulation', str(scenario),
                '--output', str(output), '--nodes', '1', '--base-port', str(args.base_port + len(outcomes) * 100),
                '--timeout', '60', '--extra-config', str(extra)], check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, mode), namespace=namespace, scenario=name))
            write(root / 'outcomes.json', dict(jar_sha256=hashlib.sha256(jar.read_bytes()).hexdigest(), outcomes=outcomes))
            print(json.dumps(outcomes[-1]), flush=True)

if __name__ == '__main__': main()
