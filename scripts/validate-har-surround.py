#!/usr/bin/env python3
"""Validate HAR cardinal enclosure using actual police bodies and topology walls."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

retreat = runpy.run_path(str(Path(__file__).with_name('validate-har-retreat.py')))
teams = retreat['teams']
write, java = teams['write'], teams['java']

def prepare(root, namespace, mode, jar, generator, env):
    scenario = retreat['prepare'](root, namespace, 'exhausted', jar, generator, env)
    target_path = root / 'data/har_target.json'
    target_rows = json.loads(target_path.read_text())
    body = target_rows[0]['data']['content']
    position = {'x': 0.125 if mode == 'mixed' else 1.125, 'y': 1.125}
    body['originalPlan'][0]['spatial']['points'] = [position]
    runtime = body['civil']['config']['harRuntime']
    runtime.pop('retreat')
    runtime['surround'] = {'probeDistanceMeters': 0.25}
    write(target_path, target_rows)
    police_path = root / 'data/har_officers.json'
    officers = json.loads(police_path.read_text())
    positions = [{'x': 1.125, 'y': 1.375}, {'x': 1.375, 'y': 1.125},
                 {'x': 0.875 if mode == 'three-police' else 1.375, 'y': 1.125 if mode == 'three-police' else 1.375}] + [
                    {'x': 2.125 + i * 0.25, 'y': 2.875} for i in range(3)]
    if mode == 'mixed':
        positions = [{'x': 0.125, 'y': 1.375}] + [{'x': 0.125, 'y': 2.125 + i * 0.25} for i in range(5)]
    if mode == 'walls':
        officers = []
    for row, point in zip(officers, positions):
        row['data']['content']['originalPlan'][0]['spatial']['points'] = [point]
    write(police_path, officers)
    if mode in ('mixed', 'walls'):
        topology_path = root / 'data/har-topology.json'
        topology = json.loads(topology_path.read_text())
        old_digest = body['spatialVision']['topology']['topologySha256']
        vertices = ([{'x': 0, 'y': 0}, {'x': 0.25, 'y': 0}, {'x': 0.25, 'y': 4}, {'x': 0, 'y': 4}] if mode == 'mixed' else
                    [{'x': 1, 'y': 1}, {'x': 1.25, 'y': 1}, {'x': 1.25, 'y': 1.25}, {'x': 1, 'y': 1.25}])
        topology['surfaces'][0]['area']['vertices'] = vertices
        write(topology_path, topology)
        digest = next(line for line in java(jar, 'org.interscity.htc.model.spatial.walking.SpatialTopologyResources', topology_path, env).splitlines()
                      if re.fullmatch('[0-9a-f]{64}', line))
        for path in (root / 'data').glob('*.json'):
            if path != topology_path:
                path.write_text(path.read_text().replace(old_digest, digest))
        simulation = teams['read_simulation'](scenario)
        resource = next(r for r in simulation['globalDataSources'] if r['id'] == 'har-site')
        resource['sha256'] = hashlib.sha256(topology_path.read_bytes()).hexdigest()
        teams['write_scenario'](scenario, simulation)
    return scenario

def validate(output, mode):
    result = json.loads((output / 'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label): return [r['data'] for r in rows if r.get('event_type') == label]
    steps = events('har_runtime_step')
    assert [s['tick'] for s in steps] == list(range(4, 12)), steps
    expected = {'three-police': {'North', 'East', 'West'}, 'two-police': {'North', 'East'},
                'mixed': {'North', 'East', 'West'}, 'walls': {'North', 'East', 'South', 'West'}}[mode]
    for step in steps:
        assert set(step['blocked_directions']) == expected, step
        assert step['surrounded'] == (len(expected) >= 3), step
        assert step['events'].count('Surrounded') == int(len(expected) >= 3), step
        assert step['mode'] == ('Retreat' if mode == 'two-police' else 'Violent'), step
        assert step['energy'] == 0, step
        obstacles = step['cardinal_obstacles']
        assert sum(b['obstacle'] == 'Wall' for b in obstacles) == (2 if mode == 'mixed' else 4 if mode == 'walls' else 0), step
        assert sum(b['obstacle'] == 'Police' for b in obstacles) == (1 if mode == 'mixed' else 0 if mode == 'walls' else len(expected)), step
    completed = events('person_schedule_complete')
    assert len(completed) == (1 if mode == 'walls' else 7), completed
    assert all(d['tick'] == 25 and d['total_distance'] == 0 for d in completed), completed
    assert not events('har_runtime_suspended') and not events('har_retreat_result') and not events('person_trip_aborted')
    return dict(passed=True, mode=mode, runtime_cycles=len(steps), blocked_directions=sorted(expected),
        surrounded=len(expected) >= 3, completed_people=len(completed))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output-root', required=True, type=Path)
    parser.add_argument('--base-port', type=int, default=23500)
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
        for mode in ('three-police', 'two-police', 'mixed', 'walls'):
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
