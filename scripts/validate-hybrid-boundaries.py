#!/usr/bin/env python3
"""Bounded real-engine checks of independent road/intersection resolution and boundary speed.

Fresh single-node JVMs; no broker or shared stack. Needs sibling htc-scenarios and
canonical tools/scenario-db-converter, like the other validation scripts.
"""

import sys as _contract_sys
from pathlib import Path as _ContractPath
_contract_sys.path.insert(0, str(_ContractPath(__file__).resolve().parent))
from scenario_contracts import is_simulation, write_scenario


import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

CASES = {
    'meso-micro-meso': ('MESO', 'MICRO', 'MESO'),
    'micro-meso-micro': ('MICRO', 'MESO', 'MICRO'),
    'micro-micro-micro': ('MICRO', 'MICRO', 'MICRO'),
    'meso-meso-meso': ('MESO', 'MESO', 'MESO'),
}


def write(path, value):
    if is_simulation(value):
        return write_scenario(path, value)
    path.write_text(json.dumps(value, indent=2) + '\n')


def prepare(root, namespace, modes):
    workspace = Path(__file__).resolve().parents[2]
    sys.path.insert(0, str(workspace / 'tools/scenario-db-converter'))
    from scenario_output_writer import shard_and_write_actors, write_city_map_json, build_simulation_json
    root.mkdir(parents=True, exist_ok=False)

    def actor(kind, identity, state, dependencies=None):
        return dict(id=identity, typeActor=f'hybrid.actor.{kind}',
                    data=dict(dataType=f'model.hybrid.entity.state.{kind}State', content=state),
                    dependencies=dependencies or {})

    actors, nodes, edges = [], [], []
    for node in (1, 2, 3):
        state = dict(startTick=0, scheduleOnTimeManager=False, latitude=0., longitude=node*.001,
                     links={1: [11], 2: [30, 12], 3: []}[node])
        if node == 2:
            state.update(simulationMode=modes[1], junctionMovements=[dict(
                incomingLinkId=11, outgoingLinkId=12, connectorLinkId=30)])
        actors.append(actor('Node', node, state))
        nodes.append(dict(id=node, resourceId=str(node), classType='hybrid.actor.Node',
                          latitude=0., longitude=node*.001))
    for identity, start, end, length, speed, mode in (
        (11, 1, 2, 200., 36., modes[0]), (30, 2, 2, 20., 18., modes[1]),
        (12, 2, 3, 200., 36., modes[2])):
        state = dict(startTick=0, scheduleOnTimeManager=False, to=end, length=length, lanes=1,
                     speedLimit=speed, freeSpeed=speed, capacity=100., simulationMode=mode,
                     microTimeStep=.1, microTicksPerGlobalTick=10, microEntry=dict(enabled=mode == 'MICRO'))
        state['from'] = start
        if identity == 30:
            state['junctionGeometry'] = dict(nodeId=2, incomingLinkId=11, outgoingLinkId=12,
                lengthMeters=length, speedLimitMps=speed/3.6, shape=[dict(x=0., y=0.), dict(x=length, y=0.)])
        actors.append(actor('Link', identity, state, dict(
            from_node=dict(id=start, classType='hybrid.actor.Node'),
            to_node=dict(id=end, classType='hybrid.actor.Node'))))
        edges.append(dict(source_id=start, target_id=end, weight=length, label=dict(
            id=identity, resourceId=str(identity), classType='hybrid.actor.Link', length=length)))
    actors.append(actor('Car', 100, dict(startTick=1, scheduleOnTimeManager=True,
        origin=1, destination=3, actorType='Car', size=4.5, microDepartSpeed=8.,
        precomputedRoute=[dict(linkId=11, nodeId=2), dict(linkId=12, nodeId=3)])))
    counts = shard_and_write_actors(actors, root / 'data')
    write_city_map_json(dict(directed=True, nodes=nodes, edges=edges), root / 'data')
    sim = build_simulation_json(root.name, root.name, 'Synthetic hybrid boundary regression', counts,
        str(root.parent), end_tick=160, settings={'htc.time-manager.conservative-transport': 'channel-closed'})
    sim['timeManagerType'] = 'discrete-event'
    write_scenario(root / 'simulation.json', sim)
    if namespace != 'hybrid':
        for path in (root / 'data').glob('*.json'):
            path.write_text(path.read_text().replace('hybrid.', namespace + '.'))
        sim = json.loads(json.dumps(sim).replace('hybrid.', namespace + '.'))
        sim['requiredModelNamespace'] = namespace
        write_scenario(root / 'simulation.json', sim)
    return root / 'simulation.json'


def validate(output, modes):
    result = json.loads((output / 'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]

    def events(label):
        return [r['data'] for r in rows if r.get('event_type') == label]

    entries = events('enter_micro_link')
    leaves = events('leave_micro_link')
    meso = events('enter_link')
    completed = events('journey_completed')
    assert len(completed) == 1 and completed[0]['total_distance'] == 420., completed
    expected_micro = {link for link, mode in zip((11, 30, 12), modes) if mode == 'MICRO'}
    assert {int(e['link_id']) for e in entries} == expected_micro, entries
    assert len(entries) == len(leaves) == len(expected_micro)
    assert {int(e['link_id']) for e in meso} == {11, 30, 12} - expected_micro, meso
    assert len(events('junction_connector_admitted')) == 1
    by_link = {int(e['link_id']): e for e in entries}
    if 30 in by_link:
        assert 0 < by_link[30]['initial_velocity'] <= 5., by_link[30]
    if 12 in by_link:
        assert 0 < by_link[12]['initial_velocity'] <= 10., by_link[12]
    assert not any(e.get('vaporized') or e.get('was_teleported') for e in completed), completed
    return dict(passed=True, distance_m=420., micro_entries={k: e['initial_velocity'] for k, e in by_link.items()},
                jar_sha256=result['jarSha256'], artifact_root=str(output))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--base-port', type=int, default=54600)
    parser.add_argument('--timeout', type=float, default=60)
    parser.add_argument('--link-owned-exit', action='store_true',
                        help='exercise mobility MESO exit scheduling owned by the Link')
    parser.add_argument('--namespaces', nargs='+', choices=('hybrid', 'mobility'), default=['hybrid', 'mobility'])
    parser.add_argument('--cases', nargs='+', choices=CASES, default=list(CASES))
    args = parser.parse_args()
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    launcher = Path(__file__).resolve().parents[2] / 'htc-scenarios/scripts/scenario/run_cluster_validation.py'
    outcomes = []
    for namespace in args.namespaces:
        for case in args.cases:
            sim = prepare(root / f'{namespace}-{case}', namespace, CASES[case])
            extra = root / 'runtime.conf'
            extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n'
                'htc.mobility.micro-delegated-scheduling=false\n'
                f'htc.mobility.link-owned-exit={str(args.link_owned_exit).lower()}\n'
                'htc.report-manager.kafka.micro-update-report-every=1\n')
            output = root / f'run-{namespace}-{case}'
            subprocess.run([sys.executable, str(launcher), '--jar', str(args.jar.resolve()),
                '--simulation', str(sim), '--output', str(output), '--base-port', str(args.base_port),
                '--nodes', '1', '--timeout', str(args.timeout), '--extra-config', str(extra)],
                env=dict(os.environ, HTC_MODEL_NAMESPACE=namespace), check=True, stdout=subprocess.DEVNULL)
            outcomes.append(dict(validate(output, CASES[case]), namespace=namespace, case=case,
                                 link_owned_exit=args.link_owned_exit))
            write(root / 'outcomes.json', dict(jar_sha256=hashlib.sha256(args.jar.read_bytes()).hexdigest(), outcomes=outcomes))
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == '__main__':
    main()
