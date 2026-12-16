#!/usr/bin/env python3
"""Validate perceived ongoing capture of another visible HAR civilian."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

teams = runpy.run_path(str(Path(__file__).with_name('validate-har-teams.py')))
write, java = teams['write'], teams['java']

def prepare(root, namespace, mode, jar, generator, env):
    scenario = teams['prepare'](root, namespace, 'mission-bystander', jar, generator, env)
    team_path = root / 'data/har_teams.json'
    rows = json.loads(team_path.read_text())[:1]
    if mode == 'unassigned':
        rows = []
    elif mode == 'cancelled':
        rows[0]['data']['content']['endTick'] = 10
    write(team_path, rows)
    observer_path = root / 'data/har_partner.json'
    rows = json.loads(observer_path.read_text())
    observer = rows[0]['data']['content']
    observer['originalPlan'][0]['spatial']['points'] = [{'x': 0.375, 'y': 0.875}]
    runtime = observer['civil']['config']['harRuntime']
    runtime.update(initialMode='Violent', captureTeamPerception=False, otherArrestPerception=True,
        individual={'grievance': 0, 'riskAversion': 1, 'neuroticism': 0.5, 'violenceThreshold': 0.2})
    write(observer_path, rows)
    if mode != 'visible':
        write(root / 'data/har_sentinel.json', [])
        path = root / 'data/har_target.json'
        rows = json.loads(path.read_text())
        rows[0]['data']['content']['civil']['config']['harPerception']['resistance'] = 1000
        write(path, rows)
    if mode == 'hidden-target':
        path = root / 'data/har-topology.json'
        topo = json.loads(path.read_text()); owner = topo['surfaces'][0]['owner']
        old = observer['spatialVision']['topology']['topologySha256']
        def surface(name, low, high):
            return {'id': name, 'owner': owner, 'area': {'vertices': [
                {'x': low, 'y': 0}, {'x': high, 'y': 0}, {'x': high, 'y': 4}, {'x': low, 'y': 4}]}}
        topo['surfaces'] = [surface('left', 0, 0.5), surface('right', 0.75, 4)]
        write(path, topo)
        digest = next(line for line in java(jar, 'org.interscity.htc.model.spatial.walking.SpatialTopologyResources', path, env).splitlines()
                      if re.fullmatch('[0-9a-f]{64}', line))
        for data in (root / 'data').glob('*.json'):
            if data != path:
                data.write_text(data.read_text().replace(old, digest))
        simulation = teams['read_simulation'](scenario)
        next(r for r in simulation['globalDataSources'] if r['id'] == 'har-site')['sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
        teams['write_scenario'](scenario, simulation)
    return scenario

def validate(output, mode):
    result = json.loads((output / 'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label): return [r['data'] for r in rows if r.get('event_type') == label]
    steps = sorted((s for s in events('har_runtime_step') if str(s['person_id']) == '900004'), key=lambda s: s['tick'])
    assert [s['tick'] for s in steps] == list(range(4, 20)), steps
    assert all(s['as_of_tick'] == s['tick'] - 1 and s['energy'] == 300 for s in steps), steps
    assert not events('har_runtime_suspended'), events('har_runtime_suspended')
    assert all(not any(e in ('BeingArrested', 'FeelingArrested') for e in s['events']) for s in steps), steps
    witnessed = [s for s in steps if s['arrest_other_around']]
    dispatched = events('har_team_dispatched')
    changes = events('har_police_mission_changed')
    if mode in ('visible', 'cancelled'):
        assert witnessed and len(dispatched) == 1 and dispatched[0]['target_id'] == 900002, (witnessed, dispatched)
        first = witnessed[0]
        assert first['previous_mode'] == 'Violent' and first['mode'] == 'Peaceful', first
        assert all(s['other_arrest_targets'] == [900002] for s in witnessed), witnessed
        assert all(s['mode'] == ('Peaceful' if s['tick'] >= first['tick'] else 'Violent') for s in steps), steps
        close = events('har_capture_closed')[0]['tick']
        assert not any(s['arrest_other_around'] for s in steps if s['as_of_tick'] >= close), (steps, close)
        for step in witnessed:
            active = [d for d in changes if d['target_id'] == 900002 and d['from_tick'] <= step['as_of_tick']]
            assert active and set(step['other_arrest_workers']) <= {d['worker_id'] for d in active}, (step, active)
    else:
        assert not witnessed and all(s['mode'] == 'Violent' for s in steps), steps
        if mode == 'unassigned':
            assert not dispatched and not changes, (dispatched, changes)
        else:
            assert len(dispatched) == 1 and dispatched[0]['target_id'] == 900002, dispatched
            assert all(s['police'] == 1 for s in steps), steps
            assert any(str(d['police_id']) == '201' and d['target_id'] == 900002 for d in changes), changes
    captures = events('har_capture_confirmed')
    if mode == 'visible':
        assert len(captures) == 1 and captures[0]['target_id'] == 900002, captures
        placed = [d for d in events('spatial_walk_progress') if str(d['person_id']) == '900003' and d['completed']]
        assert len(placed) == 1 and captures[0]['tick'] < placed[0]['tick'] < 25, placed
    else:
        assert not captures, captures
    completed = events('person_schedule_complete')
    assert len(completed) == 8 and all(d['tick'] == 25 for d in completed), completed
    assert not events('person_trip_aborted') and not events('civil_detained')
    return dict(passed=True, mode=mode, observer_cycles=len(steps), witnessed_cycles=len(witnessed),
        confirmed_captures=len(captures), completed_people=len(completed))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output-root', required=True, type=Path)
    parser.add_argument('--base-port', type=int, default=24500)
    args = parser.parse_args()
    root, jar = args.output_root.resolve(), args.jar.resolve(); root.mkdir(parents=True, exist_ok=False)
    contracts = root / 'contracts'; env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    os.environ['HTC_CONFIGURATION_SCHEMAS_DIR'] = str(contracts)
    java(jar, 'org.interscity.htc.core.util.scenario.ScenarioContractExport', contracts, env)
    java(jar, 'org.interscity.htc.core.modelbinding.ModelCatalogExport', contracts / 'models', env)
    scripts = Path(__file__).resolve().parents[2] / 'htc-scenarios/scripts/scenario'
    extra = root / 'runtime.conf'; extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes = []
    for namespace in ('hybrid', 'mobility'):
        for mode in ('visible', 'cancelled', 'unassigned', 'hidden-target'):
            name = f'{namespace}-{mode}'; scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, jar, scripts / 'generate_hybrid_scenario.py', scoped)
            output = root / f'run-{name}'
            subprocess.run([sys.executable, str(scripts / 'run_cluster_validation.py'), '--jar', str(jar), '--simulation', str(scenario),
                '--output', str(output), '--nodes', '1', '--base-port', str(args.base_port + len(outcomes) * 100),
                '--timeout', '60', '--extra-config', str(extra)], check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, mode), namespace=namespace, scenario=name))
            write(root / 'outcomes.json', dict(jar_sha256=hashlib.sha256(jar.read_bytes()).hexdigest(), outcomes=outcomes))
            print(json.dumps(outcomes[-1]), flush=True)

if __name__ == '__main__': main()
