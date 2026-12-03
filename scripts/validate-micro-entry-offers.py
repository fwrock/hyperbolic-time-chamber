#!/usr/bin/env python3
"""Validate MICRO pre-entry decisions using the real engine and Person/Car protocol."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys

MODES = ('enter', 'reroute', 'wait', 'unknown', 'changed', 'partial')


def load_helper():
    spec = importlib.util.spec_from_file_location('micro_disruptions', Path(__file__).with_name('validate-micro-disruption-events.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def prepare(helper, generator, root, ns, mode, accounted):
    sim, first, ids = helper.prepare(generator, root, ns, 'person')
    links = helper.read(root / 'data/links_0.json')
    road = next(l['data']['content'] for l in links if l['id'] == first)
    factor = .1 if mode in ('reroute', 'wait') else .5
    event = {'id': 'offered-zone', 'beginTick': 0, 'endTick': 20 if mode == 'wait' else 100,
             'speedFactor': factor, 'announceClearance': mode == 'wait'}
    if mode == 'partial':
        road['laneChanging'] = {'model': 'Mobil'}
        event.update(speedFactor=1, closedLanes=[0], fromPositionMeters=60, toPositionMeters=80)
    road['disruptions'] = [event]
    if mode == 'changed':
        road['disruptions'].append({'id': 'new-block', 'beginTick': 12, 'endTick': 25, 'blockPassage': True})
    city = helper.read(root / 'data/city_map.json')
    if accounted and mode == 'reroute':
        # Accounted initial routing receives physical link costs, replacing the
        # helper's graph-only preference. Break the equal-length route tie so
        # this case necessarily reaches the offer before choosing a detour.
        other = 3 if road['to'] == 2 else 2
        detour_links = set()
        for link in links:
            state = link['data']['content']
            if (state['from'], state['to']) in ((1, other), (other, 4)):
                state['length'] = 201
                detour_links.add(link['id'])
        for edge in city['edges']:
            if edge['label']['id'] in detour_links:
                edge['label']['length'] = edge['weight'] = 201
    if mode == 'wait':
        other = 3 if road['to'] == 2 else 2
        longer = set()
        for link in links:
            state = link['data']['content']
            if (state['from'], state['to']) in ((1, other), (other, 4)):
                state['length'] = 1000
                longer.add(link['id'])
        for edge in city['edges']:
            if edge['label']['id'] in longer:
                edge['label']['length'] = edge['weight'] = 1000
    if mode == 'unknown':
        city['edges'] = [e for e in city['edges'] if e['source_id'] != 1 or e['label']['id'] == first]
    helper.write(root / 'data/city_map.json', city)
    helper.write(root / 'data/links_0.json', links)
    people = helper.read(root / 'data/persons_0.json')
    p = people[0]['data']['content']
    p['disruptionPolicy'].update(acceptableDelayTicks=30 if mode in ('enter', 'partial') else 0,
        maximumWaitTicks=30 if mode == 'wait' else 10 if mode == 'unknown' else 0,
        reconsiderAfterTicks=5, minimumRerouteBenefitTicks=1)
    if mode == 'changed':
        p['disruptionPolicy']['response'] = 'Continue'
    helper.write(root / 'data/persons_0.json', people)
    if accounted:
        worker = root / 'data/routing_0.json'
        helper.write(worker, [{'id': 900001, 'typeActor': f'{ns}.actor.RoutingService',
                              'data': {'dataType': f'model.{ns}.entity.state.RoutingServiceState',
                                       'content': {'startTick': 0, 'scheduleOnTimeManager': False}}}])
        config = helper.read(sim)
        config['actorsDataSources'].append({'id': 'routing_0', 'classType': f'{ns}.actor.RoutingService',
            'creationType': 'LoadBalancedDistributed', 'loadingStrategy': 'EAGER', 'entityLifecycle': 'STATIC',
            'dataSource': {'sourceType': 'json', 'info': {'path': str(worker)}}})
        helper.write(sim, config)
    return sim, first


def validate(helper, output, mode, first, expected_distance=400):
    result = helper.read(output / 'result.json')
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label):
        return [r['data'] for r in rows if r.get('event_type') == label]
    offers = events('link_entry_offer')
    decisions = events('person_entry_decision')
    actions = [d['action'] for d in decisions]
    assert offers and decisions, (mode, 'missing offer or decision')
    completed = [r['data'] for r in rows if r['data'].get('event_type') == 'schedule_complete']
    assert len(completed) == 1 and completed[0]['total_distance'] == expected_distance and completed[0]['total_trips'] == 1, completed
    assert not any(r['data'].get('was_teleported') or r['data'].get('vaporized') or
                   'teleport' in str(r['data'].get('completion_reason', '')).lower() for r in rows)
    interruptions = events('person_journey_interrupted')
    entries = events('enter_micro_link')
    exits = events('leave_micro_link')
    if mode in ('enter', 'partial'):
        assert actions == ['Enter'] and len(entries) == len(exits) == 1 and not interruptions, (actions, interruptions)
    if mode == 'partial':
        assert any(d['reason'] == 'disruption_avoidance' for d in events('lane_change'))
    if mode == 'reroute':
        assert actions == ['Reroute'] and not entries and not interruptions, (actions, entries, interruptions)
    if mode == 'wait':
        assert actions == ['Wait'] and decisions[0]['reason'] == 'AnnouncedClearance', decisions
        assert len(entries) == 1 and entries[0]['tick'] >= 20 and not interruptions
    if mode == 'unknown':
        assert actions == ['Wait', 'Wait', 'Enter'], decisions
        assert decisions[-1]['reason'] == 'WaitBudgetExhausted' and entries[0]['tick'] >= 21 and not interruptions
    if mode == 'changed':
        assert actions[0] == 'Enter' and events('link_disruption_entry_denied'), decisions
        assert all(not 12 <= e['tick'] < 25 for e in entries)
    return {'mode': mode, 'passed': True, 'actions': actions, 'offers': len(offers),
            'interruptions': len(interruptions), 'micro_entries': len(entries),
            'total_distance': completed[0]['total_distance'], 'first_link': first,
            'artifact_root': str(output), 'jar_sha256': result['jarSha256']}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--jar', type=Path, required=True)
    ap.add_argument('--output-root', type=Path, required=True)
    ap.add_argument('--base-port', type=int, default=36600)
    ap.add_argument('--timeout', type=float, default=120)
    ap.add_argument('--namespaces', nargs='+', choices=('hybrid', 'mobility'), default=['hybrid', 'mobility'])
    ap.add_argument('--modes', nargs='+', choices=MODES, default=MODES)
    ap.add_argument('--accounted', action='store_true')
    args = ap.parse_args()
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    helper = load_helper()
    scripts = Path(__file__).resolve().parents[2] / 'htc-scenarios/scripts/scenario'
    extra = root / 'runtime.conf'
    extra.write_text('htc.runtime.mode="single-node"\nhtc.mobility.link-owned-exit=true\n'
                     'htc.mobility.micro-delegated-scheduling=false\n'
                     'htc.report-manager.kafka.micro-update-report-every=1\n' +
                     ('htc.routing.cache-strategy="accounted"\nhtc.routing.accounted.worker-ids=[900001]\n' if args.accounted else ''))
    results = []
    for ns in args.namespaces:
        for mode in args.modes:
            sim, first = prepare(helper, scripts / 'generate_hybrid_scenario.py', root / f'{ns}-{mode}', ns, mode, args.accounted)
            output = root / f'run-{ns}-{mode}'
            subprocess.run([sys.executable, str(scripts / 'run_cluster_validation.py'), '--jar', str(args.jar.resolve()),
                            '--simulation', str(sim), '--output', str(output), '--base-port', str(args.base_port),
                            '--nodes', '1', '--timeout', str(args.timeout), '--extra-config', str(extra)],
                           env=dict(os.environ, HTC_MODEL_NAMESPACE=ns), check=True, stdout=subprocess.DEVNULL)
            distance = 402 if args.accounted and mode == 'reroute' else 400
            results.append(dict(validate(helper, output, mode, first, distance), namespace=ns, accounted=args.accounted))
            helper.write(root / 'outcomes.json', results)
            print(json.dumps(results[-1]), flush=True)


if __name__ == '__main__':
    main()
