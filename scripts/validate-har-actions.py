#!/usr/bin/env python3
"""Real TM validation for HAR flocking, presence contagion, attacks and damageable item lifecycle."""
import argparse
import copy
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
MODES = ('flock-free', 'flock-occupied', 'contagion-active', 'contagion-weak', 'contagion-hidden',
         'attack-item', 'attack-police', 'attack-approach', 'attack-disabled')


def prepare(root, namespace, mode, jar, generator, env):
    social = mode.startswith(('flock-', 'contagion-'))
    scenario = teams['prepare'](root, namespace, 'runtime-pair' if social else 'runtime-inhibited', jar, generator, env)
    simulation = teams['read_simulation'](scenario)
    write(root / 'data/har_teams.json', [])
    target_path = root / 'data/har_target.json'
    rows = json.loads(target_path.read_text())
    target = rows[0]['data']['content']
    main_position = {'x': 0.375 if social else 0.875, 'y': 0.875}
    target['originalPlan'][0]['spatial']['points'] = [main_position]
    runtime = target['civil']['config']['harRuntime']
    runtime.update(endTick=12, initialMode='Peaceful' if social else 'Violent',
        individual={'grievance': 0, 'riskAversion': 1, 'neuroticism': 0.5,
                    'initialEnergy': 300 if social else 1.5, 'violenceThreshold': 0.2})
    target['civil']['config'].pop('harCapture', None)
    officers_path = root / 'data/har_officers.json'
    officers = []
    if social:
        partner_path = root / 'data/har_partner.json'
        peers = json.loads(partner_path.read_text())
        peer = peers[0]['data']['content']
        peer['originalPlan'][0]['spatial']['points'] = [{'x': 0.875, 'y': 0.875}]
        peer['originalPlan'][-1]['endTime']['tick'] = 25
        peer['civil']['config'] = copy.deepcopy(target['civil']['config'])
        if mode.startswith('flock-'):
            runtime['flocking'] = dict(speedMetersPerSecond=0.25, neighborRangeMeters=3, separationMeters=0.5,
                separationWeight=0, cohesionWeight=1, imitationWeight=0)
        else:
            peer['civil']['config']['harRuntime'].update(initialMode='Retreat',
                contagion=dict(charisma=0.5, receptivity=0.5, threshold=0.25))
            runtime['contagion'] = dict(charisma=0.5, receptivity=0.5, threshold=0.251 if mode == 'contagion-weak' else 0.25)
            officers = json.loads(officers_path.read_text())[:1]
            officers[0]['data']['content']['originalPlan'][0]['spatial']['points'] = [{'x': 1.125, 'y': 0.875}]
            officers[0]['data']['content']['civilPolice'] = {'config': {}}
        write(partner_path, peers)
    else:
        runtime['attack'] = dict(rangeMeters=0.5, damagePerSecond=1, approachSpeedMetersPerSecond=0.25)
        if mode == 'attack-item':
            item_path = root / 'data/har_items.json'
            held = target['originalPlan'][0]['spatial']
            write(item_path, [{'id': 900006, 'typeActor': 'civil.actor.DamageableItem', 'creationType': 'LoadBalancedDistributed',
                'data': {'dataType': 'model.civil.entity.state.DamageableItemState', 'content': dict(
                    endTick=20, domain=held['originDomain'], position={'x': 1.125, 'y': 0.875},
                    topology=target['spatialVision']['topology'], resistance=0.5, respawnDelayTicks=2,
                    impact={'contactRangeMeters': 0.5})}}])
            simulation['actorsDataSources'].append(dict(id='har-items',classType='civil.actor.DamageableItem',
                creationType='LoadBalancedDistributed',loadingStrategy='EAGER',entityLifecycle='STATIC',
                dataSource=dict(sourceType='json',info={'path':str(item_path)})))
        else:
            officers = json.loads(officers_path.read_text())[:1]
            officers[0]['data']['content']['originalPlan'][0]['spatial']['points'] = [
                {'x': 1.875 if mode == 'attack-approach' else 1.125, 'y': 0.875}]
            officers[0]['data']['content']['civilPolice'] = {'config': {} if mode == 'attack-disabled' else
                {'harImpact': {'contactRangeMeters': 0.5}}}
    write(officers_path, officers)
    write(target_path, rows)
    if mode == 'flock-occupied':
        blocker_path = root / 'data/flock_blocker.json'
        blocker = copy.deepcopy(target)
        blocker.pop('civil'); blocker.pop('spatialVision')
        blocker['originalPlan'][0]['spatial']['points'] = [{'x': 0.625, 'y': 0.875}]
        write(blocker_path, [{'id': 900005, 'typeActor': f'{namespace}.actor.Person', 'creationType': 'LoadBalancedDistributed',
            'data': {'dataType': f'model.{namespace}.entity.state.PersonState', 'content': blocker}}])
        simulation['actorsDataSources'].append(dict(id='flock-blocker',classType=f'{namespace}.actor.Person',
            creationType='LoadBalancedDistributed',loadingStrategy='EAGER',entityLifecycle='STATIC',
            dataSource=dict(sourceType='json',info={'path':str(blocker_path)})))
    if mode == 'contagion-hidden':
        path = root / 'data/har-topology.json'
        topo = json.loads(path.read_text()); owner = topo['surfaces'][0]['owner']
        old = target['spatialVision']['topology']['topologySha256']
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
        next(r for r in simulation['globalDataSources'] if r['id'] == 'har-site')['sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
    teams['write_scenario'](scenario, simulation)
    return scenario


def validate(output, mode):
    result = json.loads((output / 'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']), result
    rows = [json.loads(line) for p in (output / 'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label): return [r['data'] for r in rows if r.get('event_type') == label]
    steps = sorted((s for s in events('har_runtime_step') if str(s['person_id']) == '900002'), key=lambda s: s['tick'])
    assert [s['tick'] for s in steps] == list(range(4, 12)), steps
    assert all(s['as_of_tick'] == s['tick'] - 1 for s in steps), steps
    assert not events('har_runtime_suspended'), events('har_runtime_suspended')
    moves = events('har_flock_result') + events('har_attack_approach_result')
    assert all(m['tick'] == m['issued_tick'] + 1 and m['distance_m'] <= 0.25 + 1e-8 for m in moves), moves
    assert len({(m['person_id'],m['motion_id']) for m in moves}) == len(moves), moves
    hits, impacts = events('har_attack_result'), events('har_physical_impact')
    complete = events('person_schedule_complete')
    assert complete and all(p['tick'] == 25 for p in complete), complete
    assert not events('har_capture_confirmed') and not events('person_trip_aborted') and not events('civil_detained')
    distance = sum(m['distance_m'] for m in moves)
    if mode.startswith('flock-'):
        assert moves and not hits and not impacts, (moves,hits,impacts)
        assert all(m['energy'] == 300 for m in moves) and all(s['mode'] == 'Peaceful' and s['energy'] == 300 for s in steps), (steps,moves)
        if mode == 'flock-free':
            assert abs(distance - 0.25) < 1e-8 and any(m['status'] == 'Occupied' for m in moves), moves
        else:
            assert distance == 0 and all(m['status'] == 'Occupied' for m in moves), moves
    elif mode.startswith('contagion-'):
        assert not moves and not hits, (moves,hits)
        assert all(s['energy'] == 300 for s in steps), steps
        if mode == 'contagion-active':
            assert steps[0]['mode'] == 'Peaceful' and steps[0]['contagion_signals'] == 0, steps
            assert any(s['mode'] == 'Retreat' and s['contagion_signals'] > 0 for s in steps[1:]), steps
            assert all(s['mode'] == 'Retreat' for s in steps[1:]), steps
        else:
            assert all(s['mode'] == 'Peaceful' and s['contagion_signals'] == 0 for s in steps), steps
        if mode == 'contagion-hidden':
            assert all(s['police'] == 0 and s['flock_neighbors'] == 0 for s in steps), steps
    else:
        successful = [h for h in hits if h['result'] == 'Hit']
        if mode == 'attack-disabled':
            assert hits and all(h['result'] == 'Disabled' and h['energy'] == 1.5 for h in hits) and not impacts, (hits,impacts)
        else:
            assert len(successful) == len(impacts) == 2, (hits,impacts)
            assert [h['energy'] for h in sorted(successful,key=lambda h:h['tick'])] == [0.5,-0.5], hits
            assert all(i['result'] == 'Hit' and i['damage'] == 1 and i['as_of_tick'] == i['tick'] - 1 for i in impacts), impacts
            assert any(s['energy'] == -0.5 for s in steps), steps
            if mode == 'attack-item':
                exhausted = [d for d in events('har_item_removed') if d['reason'] == 'exhausted']
                placed = events('har_item_placed')
                assert len(exhausted) == 2 and len(placed) == 3, (exhausted,placed)
                assert [p['generation'] for p in sorted(placed,key=lambda p:p['tick'])] == [1,2,3], placed
                for removal in exhausted:
                    assert any(p['generation'] == removal['generation'] + 1 and p['tick'] >= removal['respawn_tick'] for p in placed), (removal,placed)
            else:
                assert not events('har_item_removed') and any(str(c['person_id']) == '201' for c in complete), complete
            if mode == 'attack-approach':
                assert moves and abs(distance - 0.5) < 1e-8, moves
                assert all(m['energy'] == 1.5 for m in moves), moves
                assert min(h['tick'] for h in successful) >= max(m['tick'] for m in moves), (moves,hits)
        for step in steps:
            paid = sum(h['result'] == 'Hit' for h in hits if h['tick'] < step['tick'])
            assert abs(step['energy'] - (1.5 - paid)) < 1e-8, (step,hits)
    own = next(c for c in complete if str(c['person_id']) == '900002')
    assert abs(own['total_distance'] - distance) < 1e-8, (own,moves)
    return dict(passed=True,mode=mode,cycles=len(steps),moves=len(moves),distance_m=distance,
        confirmed_hits=sum(h['result']=='Hit' for h in hits),impacts=len(impacts),contagion_cycles=sum(s['contagion_signals']>0 for s in steps),
        items_placed=len(events('har_item_placed')),completed_people=len(complete))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output-root', required=True, type=Path)
    parser.add_argument('--base-port', type=int, default=23500)
    parser.add_argument('--modes',nargs='+',choices=MODES,default=MODES)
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
    for namespace in ('hybrid','mobility'):
        for mode in args.modes:
            name = f'{namespace}-{mode}'
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root/name,namespace,mode,jar,scripts/'generate_hybrid_scenario.py',scoped)
            output = root / f'run-{name}'
            subprocess.run([sys.executable,str(scripts/'run_cluster_validation.py'),'--jar',str(jar),'--simulation',str(scenario),
                '--output',str(output),'--nodes','1','--base-port',str(args.base_port+len(outcomes)*100),
                '--timeout','60','--extra-config',str(extra)],check=True,stdout=subprocess.DEVNULL,env=scoped)
            outcomes.append(dict(validate(output,mode),namespace=namespace,scenario=name))
            write(root/'outcomes.json',dict(jar_sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),outcomes=outcomes))
            print(json.dumps(outcomes[-1]),flush=True)

if __name__ == '__main__': main()
