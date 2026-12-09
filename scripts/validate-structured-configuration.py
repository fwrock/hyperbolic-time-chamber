#!/usr/bin/env python3
"""Compare structured inputs and their equivalent legacy inputs in isolated real engine JVMs."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys


def read(path):
    return json.loads(path.read_text())


def write(path, value):
    path.write_text(json.dumps(value, indent=2) + '\n')


def legacy(root):
    grouped = read(root / 'simulation.json')
    profile = read(root / grouped['executionSettingsFile'])
    result = {}
    for block in ('scenario', 'clock', 'resources', 'population'):
        result.update(grouped.get(block, {}))
    result['randomSeed'] = grouped['random']['seed']
    result['settings'] = dict(grouped['models'].get('parameters', {}))
    result['settings'].update(grouped.get('observations', {}).get('parameters', {}))
    for block in ('synchronization', 'reporters', 'allocation', 'execution'):
        result['settings'].update(profile.get(block, {}).get('parameters', {}))
    result.update({k: v for k, v in profile.get('execution', {}).items() if k != 'parameters'})
    result['timeManagerType'] = profile.get('synchronization', {}).get('timeManagerType', 'discrete-event')
    for key in ('cityMapFile', 'transitMapFile', 'transitRoutesFile'):
        if key in result:
            result[key] = str(root / result[key])
    for source in result['actorsDataSources']:
        source['dataSource']['info']['path'] = str(root / source['dataSource']['info']['path'])
    write(root / 'simulation.json', result)


def validate_schemas(example):
    from jsonschema import Draft202012Validator
    for filename, schema in (('simulation.json', 'simulation.schema.json'),
                             ('simulation.settings.json', 'simulation.settings.schema.json')):
        contract = read(example / 'schemas' / schema)
        Draft202012Validator.check_schema(contract)
        Draft202012Validator(contract).validate(read(example / filename))


def observations(output):
    status = read(output / 'result.json')
    assert status['engineCompleted'] and not status['runtimeFailed'] and not any(status['engineErrors']), status
    log = (output / 'runtime.log').read_text()
    owners = set(re.findall(r'\[RUNTIME-MEMBERSHIP\].*owner=(\S+) workers=2', log))
    assert len(owners) == 2, owners  # the launcher's default is one; the referenced profile must win
    rows = [json.loads(line) for path in (output / 'reports').rglob('*.jsonl') for line in path.read_text().splitlines()]
    labels = ('enter_link', 'leave_link', 'enter_micro_link', 'leave_micro_link', 'journey_completed')
    data = [r['data'] for r in rows if r.get('event_type') in labels]
    completed = [r for r in data if r['event_type'] == 'journey_completed']
    assert len(completed) == 1 and completed[0]['total_distance'] == 420, completed
    entry = [r for r in data if r['event_type'] == 'enter_micro_link']
    assert len(entry) == 1 and entry[0]['link_id'] == 30 and entry[0]['initial_velocity'] == 5., entry
    first = next(r for r in data if r['event_type'] == 'enter_link' and r['link_id'] == 11)
    assert first['calculated_speed'] == 36., first  # existing-vehicles must override inclusive density
    signature = sorted(json.dumps({k: r[k] for k in ('event_type', 'link_id', 'tick', 'initial_velocity',
        'calculated_speed', 'final_velocity', 'total_distance') if k in r}, sort_keys=True) for r in data)
    return status, signature


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output-root', required=True, type=Path)
    parser.add_argument('--base-port', type=int, default=55200)
    parser.add_argument('--policies', nargs='+', choices=('discrete-event','time-warp'),
                        default=['discrete-event','time-warp'])
    args = parser.parse_args()
    engine = Path(__file__).resolve().parents[1]
    launcher = engine.parent / 'htc-scenarios/scripts/scenario/run_cluster_validation.py'
    example = engine / 'docs/examples/configuration/structured'
    validate_schemas(example)
    root = args.output_root.resolve(); root.mkdir(parents=True, exist_ok=False)
    extra = root / 'runtime.conf'
    extra.write_text('htc.runtime.mode="single-node"\nhtc.mobility.micro-delegated-scheduling=false\n')
    results = []
    for policy in args.policies:
        baseline = None
        for mode in ('legacy', 'structured'):
            scenario = root / f'{policy}-{mode}'
            shutil.copytree(example, scenario)
            profile_path = scenario / 'simulation.settings.json'
            profile = read(profile_path)
            profile['synchronization']['timeManagerType'] = policy
            write(profile_path, profile)
            if mode == 'legacy':
                legacy(scenario)
            output = root / f'run-{policy}-{mode}'
            subprocess.run([sys.executable, str(launcher), '--jar', str(args.jar.resolve()),
                '--simulation', str(scenario / 'simulation.json'), '--output', str(output), '--nodes', '1',
                '--timeout', '60', '--base-port', str(args.base_port), '--extra-config', str(extra)],
                env=dict(os.environ, HTC_MODEL_NAMESPACE='hybrid'), check=True, stdout=subprocess.DEVNULL)
            status, signature = observations(output)
            if baseline is None:
                baseline = signature
            else:
                assert signature == baseline, dict(legacy=baseline, structured=signature)
            results.append(dict(format=mode, policy=policy, passed=True, distance_m=420, events=len(signature), time_managers=2,
                artifact_root=str(output), jar_sha256=status['jarSha256']))
            print(json.dumps(results[-1]), flush=True)
    write(root / 'outcomes.json', dict(jar_sha256=hashlib.sha256(args.jar.read_bytes()).hexdigest(),
        equivalent_events=True, schema_validation=True, outcomes=results))


if __name__ == '__main__':
    main()
