#!/usr/bin/env python3
"""One real-TM HAR scenario: urban participation, social motion, attacks, capture and routine resumption."""
import argparse
import copy
import hashlib
import json
import math
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

participation = runpy.run_path(str(Path(__file__).with_name('validate-civil-spatial-participation.py')))
write, java = participation['write'], participation['java']
WORLD, RETURNER = participation['WORLD'], participation['PERSON']
CAPTURED, PEER, SENTINEL = RETURNER + 1, RETURNER + 2, RETURNER + 3
OFFICERS, TEAM, ITEMS = (201, 202, 203), 1000, (900006, 900007)


def point(x, y): return dict(x=x, y=y)


def prepare(root, namespace, jar, generator, env):
    scenario, origin, site = participation['prepare'](root, namespace, True, jar, generator, env)
    simulation = participation['read_simulation'](scenario)
    links_path = root / 'data/links_0.json'
    links = json.loads(links_path.read_text())
    link = next(l for l in links if l['data']['content']['from'] == origin and l['data']['content']['to'] == site)
    reverse = next(l for l in links if l['data']['content']['from'] == site and l['data']['content']['to'] == origin)
    topology = dict(version=1,coordinateSystem='local-metric:har-integrated',
        grid=dict(origin=point(0,0),cellSizeMeters=0.25),surfaces=[])
    for name, kind, ident, left, right, height in (
        ('home','Node',origin,0,2,4),('corridor','Link',link['id'],2,6,4),('protest','Node',site,6,12,6)):
        topology['surfaces'].append(dict(id=name,owner=dict(kind=kind,id=ident),area=dict(vertices=[
            point(left,0),point(right,0),point(right,height),point(left,height)])))
    path = root / 'data/walking-topology.json'
    write(path,topology)
    digest = next(line for line in java(jar,'org.interscity.htc.model.spatial.walking.SpatialTopologyResources',path,env).splitlines()
                  if re.fullmatch('[0-9a-f]{64}',line))
    reference = dict(topologyId='walkway',topologySha256=digest)
    link['data']['content']['spatial'] = dict(config=reference)
    write(links_path,links)
    nodes_path = root / 'data/nodes_0.json'
    nodes = json.loads(nodes_path.read_text())
    for n in nodes:
        if n['id'] in (origin,site): n['data']['content']['spatial'] = dict(config=reference)
    write(nodes_path,nodes)
    resource = next(r for r in simulation['globalDataSources'] if r['id']=='walkway')
    resource['sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
    simulation.update(endTick=160,duration=160,dynamicActorTypes=['civil.actor.ArrestTeam'])
    def source(name,cls,dtype,rows):
        path = root/'data'/name
        write(path,[dict(id=i,typeActor=cls,creationType='LoadBalancedDistributed',data=dict(dataType=dtype,content=c)) for i,c in rows])
        simulation['actorsDataSources']=[s for s in simulation['actorsDataSources'] if s['id']!=path.stem]
        simulation['actorsDataSources'].append(dict(id=path.stem,classType=cls,creationType='LoadBalancedDistributed',
            loadingStrategy='EAGER',entityLifecycle='STATIC',dataSource=dict(sourceType='json',info=dict(path=str(path)))))
    def local_leg(node,p):
        return dict(kind='WalkLeg',originNodeId=node,destinationNodeId=node,precomputedRoute=[],
            spatial=dict(linkId=0,originDomain=dict(kind='Node',id=node),points=[p],speedMetersPerSecond=1.4,holdAtDestination=True))
    def activity(name,node,end):
        return dict(kind='Activity',activityType=name,nodeId=node,endTime=dict(kind='AtTick',tick=end))
    def body(node,p,end=100):
        return dict(originalPlan=[local_leg(node,p),activity('fixture',node,end)],spatialVision=dict(topology=reference,rangeMeters=7))
    def profile(mode='Peaceful',energy=300):
        return dict(arrestScale=2.3,riskFormula='Continuous',startTick=4,endTick=80,initialMode=mode,
            individual=dict(grievance=0,riskAversion=1,neuroticism=0.5,violenceThreshold=0.8,initialEnergy=energy,seed=17),
            contagion=dict(charisma=0.5,receptivity=0.5,threshold=0.25),
            captureTeamPerception=True,otherArrestPerception=True,retreat=dict(speedMetersPerSecond=0.25))
    def traveler(p,destination,planned,at,duration,mode='Peaceful',energy=300):
        c=body(origin,p)
        c['originalPlan']=[local_leg(origin,p),activity('home',origin,120),activity('work',origin,140)]
        c['civil']=dict(config=dict(enabled=True,behavior='Scheduled',plannedParticipation=planned,participationTick=at,
            evaluationIntervalTicks=1,evaluationEndTick=12,destinationNodeId=site,participationDurationTicks=duration,
            keepAliveAfterPlan=False,environment=dict(id=WORLD),
            spatialWalking=dict(topology=reference,speedMetersPerSecond=1.4,destinationPoint=destination,
                linkAliases=[dict(routeLinkId=reverse['id'],physicalLinkId=link['id'])]),
            harRuntime=profile(mode,energy),harPerception=dict(resistance=4),harCapture=dict(registry=dict(id=WORLD),trackModeChanges=True)))
        return c
    pacific=traveler(point(0.875,3.875),point(6.875,3.875),False,4,36)
    flock=dict(speedMetersPerSecond=0.25,neighborRangeMeters=2,separationMeters=0.5,separationWeight=1,cohesionWeight=0.2,imitationWeight=0.1)
    pacific['civil']['config']['harRuntime']['flocking']=flock
    offender=traveler(point(0.875,0.875),point(8.875,0.875),True,6,50,'Peaceful',1.5)
    offender['civil']['config']['harRuntime']['individual'].update(grievance=1,riskAversion=0,violenceThreshold=0.2)
    offender['civil']['config']['harRuntime']['attack']=dict(rangeMeters=0.5,damagePerSecond=1,approachSpeedMetersPerSecond=0.25)
    peer=body(site,point(7.875,3.875))
    peer['civil']=dict(config=dict(harRuntime=profile(),harPerception=dict(resistance=4),harCapture=dict(registry=dict(id=WORLD),trackModeChanges=True)))
    peer['civil']['config']['harRuntime'].update(startTick=20,flocking=copy.deepcopy(flock))
    source('civil_people.json','civil.actor.Civilian',f'model.{namespace}.entity.state.PersonState',[(RETURNER,pacific),(CAPTURED,offender),(PEER,peer)])
    formations=[point(8.375,1.875),point(8.875,1.875),point(9.375,1.875)]
    officers=[]
    for i,p in zip(OFFICERS,formations):
        officer=body(site,p)
        officer['civilPolice']=dict(config=dict(har=dict(team=dict(id=TEAM,classType='civil.actor.PoliceTeam'),
            speedMetersPerSecond=1,nativePerception=True),harImpact=dict(contactRangeMeters=0.5)))
        officers.append((i,officer))
    source('har_officers.json','civil.actor.Police',f'model.{namespace}.entity.state.PersonState',officers)
    team=dict(startTick=30,endTick=75,registry=dict(id=WORLD),captureActorIdBase=10000,maxCaptureActors=1,
        members=[dict(officer=dict(id=i,classType=f'civil.coupling.mobility.{namespace}.Police'),formation=p) for i,p in zip(OFFICERS,formations)],
        nativePerception=True,physicalOrders=True,confirmCaptures=True,trackModeChanges=True,captureRangeMeters=0.5)
    source('har_teams.json','civil.actor.PoliceTeam','model.civil.entity.state.PoliceTeamState',[(TEAM,team)])
    item_positions=[point(9.125,0.875),point(8.875,1.125)]
    source('har_items.json','civil.actor.DamageableItem','model.civil.entity.state.DamageableItemState',[
        (i,dict(endTick=90,domain=dict(kind='Node',id=site),position=p,topology=reference,resistance=0.5,
            respawnDelayTicks=2,impact=dict(contactRangeMeters=0.5))) for i,p in zip(ITEMS,item_positions)])
    sentinel=body(site,point(8.875,0.875));sentinel.pop('spatialVision');sentinel['startTick']=60
    source('har_sentinel.json',f'{namespace}.actor.Person',f'model.{namespace}.entity.state.PersonState',[(SENTINEL,sentinel)])
    expectations=dict(origin=origin,site=site,link=link['id'],returner=RETURNER,captured=CAPTURED,peer=PEER,sentinel=SENTINEL,
        officers=list(OFFICERS),items=list(ITEMS),formations=formations,item_positions=item_positions,
        initial_energy={str(RETURNER):300,str(CAPTURED):1.5,str(PEER):300},routine_completed_tick=140)
    write(root/'expectations.json',expectations)
    participation['write_scenario'](scenario,simulation)
    return scenario,expectations


def validate(output,e):
    result=json.loads((output/'result.json').read_text())
    assert result['engineCompleted'] and not result['runtimeFailed'] and not any(result['engineErrors']),result
    rows=[json.loads(line) for p in (output/'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label,ident=None):
        return [r['data'] for r in rows if r.get('event_type')==label and
            (ident is None or str(r['data'].get('person_id'))==str(ident))]
    for label in ('har_runtime_suspended','har_capture_rejected','person_trip_aborted','civil_return_unavailable','civil_route_unavailable','civil_detained'):
        assert not events(label),(label,events(label))
    transitions={i:sorted(events('civil_transition',i),key=lambda d:d['tick']) for i in (RETURNER,CAPTURED)}
    assert [t['phase'] for t in transitions[RETURNER]]==['Outbound','Present','Returning','Completed'],transitions
    assert [t['phase'] for t in transitions[CAPTURED]]==['Outbound','Present'],transitions
    present={i:next(t['tick'] for t in ts if t['phase']=='Present') for i,ts in transitions.items()}
    leaving=next(t['tick'] for t in transitions[RETURNER] if t['phase']=='Returning')
    assert leaving==present[RETURNER]+36,transitions
    assert transitions[RETURNER][0]['tick']==4 and transitions[CAPTURED][0]['tick']==6,transitions
    assert all(next(t for t in transitions[i] if t['phase']=='Present')['node_id']==e['site'] for i in present),transitions
    steps=events('har_runtime_step')
    for i in (RETURNER,CAPTURED,PEER):
        own=sorted((s for s in steps if str(s['person_id'])==str(i)),key=lambda s:s['tick'])
        assert own and [s['tick'] for s in own]==list(range(own[0]['tick'],own[-1]['tick']+1)),own
        assert all(s['as_of_tick']==s['tick']-1 for s in own),own
        if i in present: assert own[0]['tick']>present[i],(own,present)
        if i==RETURNER: assert all(s['tick']<=leaving for s in own),own
    activation=[s for s in events('har_runtime_step',CAPTURED) if s['previous_mode']=='Peaceful' and s['mode']=='Violent']
    assert len(activation)==1 and activation[0]['tick']>present[CAPTURED],activation
    flocks=events('har_flock_result')
    assert flocks and any(f['status']=='Holding' and f['distance_m']>0 for f in flocks),flocks
    contagious=[s for s in steps if s['contagion_signals']>0]
    assert contagious and any(s['previous_mode']=='Peaceful' and s['mode']=='Retreat' and
        not set(s['events']).intersection({'BeingArrested','FeelingArrested'}) and 'FearConfirmed' in s['emotions']
        for s in contagious),contagious
    retreats=events('har_retreat_result')
    assert any(r['distance_m']>0 for r in retreats),retreats
    hits=events('har_attack_result',CAPTURED);impacts=events('har_physical_impact')
    successful=[h for h in hits if h['result']=='Hit']
    assert len(successful)==len(impacts)==2 and {int(h['target_id']) for h in successful}==set(ITEMS),(hits,impacts)
    assert sorted(h['energy'] for h in successful)==[-0.5,0.5],successful
    exhausted=[x for x in events('har_item_removed') if x['reason']=='exhausted']
    placed=events('har_item_placed')
    assert len(exhausted)==2 and len(placed)==4,(exhausted,placed)
    for x in exhausted:
        assert any(p['item_id']==x['item_id'] and p['generation']==x['generation']+1 and p['tick']>=x['respawn_tick'] for p in placed),(x,placed)
    registrations=events('har_team_registered');dispatch=events('har_team_dispatched');captures=events('har_capture_confirmed')
    assert len(registrations)==1 and registrations[0]['status']=='Granted',registrations
    assert len(dispatch)==len(captures)==len(events('har_civil_captured',CAPTURED))==1,(dispatch,captures)
    assert int(dispatch[0]['target_id'])==CAPTURED and int(captures[0]['target_id'])==CAPTURED,(dispatch,captures)
    assert len(set(dispatch[0]['members']))==3 and set(dispatch[0]['members'])==set(OFFICERS),dispatch
    capture_tick=captures[0]['tick']
    assert max(h['tick'] for h in successful)<capture_tick<60,(successful,captures)
    progress=sorted(events('har_capture_progress'),key=lambda p:p['as_of_tick'])
    assert progress and progress[-1]['progress']>4 and len({p['as_of_tick'] for p in progress})==len(progress),progress
    physical=events('spatial_walk_progress')+events('spatial_hold_moved')
    def pose_at(ident,at):
        samples=[d for d in physical if int(d['person_id'])==ident and d['tick']<=at]
        assert samples,(ident,at)
        sample=max(samples,key=lambda d:d['tick'])
        return sample['x_m'],sample['y_m']
    for a in successful:
        attacker_position=pose_at(CAPTURED,a['as_of_tick'])
        target_position=pose_at(int(a['target_id']),a['as_of_tick'])
        assert math.dist(attacker_position,target_position)<=0.5+1e-9,(a,attacker_position,target_position)
    native=events('har_native_officer_observation')
    assert native and all(n['status']=='Complete' for n in native),native
    previous=0
    for p in progress:
        target=pose_at(CAPTURED,p['as_of_tick'])
        certain=possible=0
        assert set(p['active_members'])==set(OFFICERS),p
        for i,formation in zip(OFFICERS,e['formations']):
            x,y=pose_at(i,p['as_of_tick'])
            assert math.hypot(x-formation['x'],y-formation['y'])<=10+1e-8,(i,p)
            distance=math.hypot(x-target[0],y-target[1])
            certain+=distance<0.5-1e-9
            possible+=distance<=0.5+1e-9
        gain=p['progress']-previous
        # Do not impose another language's rounding at the exact capture boundary.
        assert certain<=gain<=possible and gain.is_integer(),(p,certain,possible)
        previous=p['progress']
    assert len(events('har_target_released'))==len(events('har_capture_closed'))==1
    assert not [s for s in steps if str(s['person_id'])==str(CAPTURED) and s['tick']>capture_tick]
    for label in ('har_attack_result','har_retreat_result','har_flock_result','civil_transition','person_activity_start'):
        assert not [d for d in events(label,CAPTURED) if d['tick']>capture_tick],(label,events(label,CAPTURED))
    sentinel=[d for d in events('spatial_walk_progress',SENTINEL) if d['completed']]
    assert len(sentinel)==1 and capture_tick<sentinel[0]['tick']<100,sentinel
    police_moves=events('har_police_motion_result')
    assert any(m['generation']>0 and m['distance_m']>0 for m in police_moves),police_moves
    for i,formation in zip(OFFICERS,e['formations']):
        returned=[m for m in police_moves if str(m['police_id'])==str(i) and m['tick']>capture_tick and m['generation']==0 and
            m['status']=='Holding' and math.hypot(m['x_m']-formation['x'],m['y_m']-formation['y'])<1e-8]
        assert returned,(i,police_moves)
    completed=events('person_schedule_complete')
    assert len(completed)==6 and {int(c['person_id']) for c in completed}=={RETURNER,PEER,SENTINEL,*OFFICERS},completed
    assert next(c for c in completed if int(c['person_id'])==RETURNER)['tick']==140,completed
    walks=events('person_walking_completed')
    assert len([w for w in walks if int(w['person_id'])==RETURNER])==3,walks
    assert len([w for w in walks if int(w['person_id'])==CAPTURED])==2,walks
    committed,released=events('spatial_transfer_committed'),events('spatial_transfer_released')
    def transfer_key(t):return (t['person_id'],t['generation'],t['source_section'],t['source_kind'],t['source_id'],t['target_kind'],t['target_id'])
    assert len(committed)==len(released)==len({transfer_key(t) for t in committed})==6 and {transfer_key(t) for t in committed}=={transfer_key(t) for t in released},(committed,released)
    for i in (RETURNER,CAPTURED,PEER):
        actions=sorted(events('har_attack_result',i),key=lambda d:d['tick'])
        for a in actions:
            paid=sum(x['result']=='Hit' for x in actions if x['tick']<a['tick'])
            run=sum(r['seconds'] for r in events('har_retreat_result',i) if r['tick']<=a['tick'])
            before=e['initial_energy'][str(i)]-paid-run
            assert abs(a['energy_before']-before)<1e-8 and abs(a['energy']-(before-(a['result']=='Hit')))<1e-8,a
        for s in [s for s in steps if int(s['person_id'])==i]:
            energy=e['initial_energy'][str(i)]-sum(a['result']=='Hit' for a in actions if a['tick']<s['tick'])-sum(r['seconds'] for r in events('har_retreat_result',i) if r['tick']<=s['tick'])
            assert abs(s['energy']-energy)<1e-8,(s,energy)
    for c in completed:
        i=int(c['person_id'])
        distance=sum(w['distance'] for w in walks if int(w['person_id'])==i)+sum(m['distance_m'] for label in ('har_flock_result','har_retreat_result','har_attack_approach_result') for m in events(label,i))
        distance+=sum(m['distance_m'] for m in police_moves if int(m['police_id'])==i)
        assert abs(c['total_distance']-distance)<1e-7,(c,distance)
    # Compare complete end-of-tick held-body samples only while the travelers are on site.
    positions={}; snapshots=0
    for tick in range(leaving):
        for label in ('spatial_walk_progress','spatial_hold_moved'):
            for d in events(label):
                if d['tick']==tick:positions[int(d['person_id'])]=(d['x_m'],d['y_m'])
        for d in events('har_item_removed'):
            if d['tick']==tick:positions.pop(int(d['item_id']),None)
        if tick==capture_tick:positions.pop(CAPTURED,None)
        if tick>max(present.values()):
            cells={}
            for i,(x,y) in positions.items():
                cell=(math.floor(x/0.25),math.floor(y/0.25))
                assert cell not in cells,(tick,i,cells.get(cell),cell,positions)
                cells[cell]=i
            snapshots+=1
    assert snapshots>0
    return dict(passed=True,returner_transitions=transitions[RETURNER],captured_transitions=transitions[CAPTURED],
        violence_activation_tick=activation[0]['tick'],capture_tick=capture_tick,confirmed_attacks=len(successful),item_reappearances=2,flock_moves=len(flocks),
        retreat_moves=len(retreats),contagion_cycles=len(contagious),runtime_cycles=len(steps),
        matched_transfers=len(committed),completed_people=len(completed),routine_completed_tick=140,
        collision_free_held_snapshots=snapshots,returned_officers=len(OFFICERS))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',required=True,type=Path)
    parser.add_argument('--output-root',required=True,type=Path)
    parser.add_argument('--base-port',type=int,default=24500)
    parser.add_argument('--namespaces',nargs='+',choices=('hybrid','mobility'),default=('hybrid','mobility'))
    args=parser.parse_args();root=args.output_root.resolve();jar=args.jar.resolve();root.mkdir(parents=True,exist_ok=False)
    jar_digest=hashlib.sha256(jar.read_bytes()).hexdigest()
    contracts=root/'contracts';env=dict(os.environ,HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts));os.environ['HTC_CONFIGURATION_SCHEMAS_DIR']=str(contracts)
    java(jar,'org.interscity.htc.core.util.scenario.ScenarioContractExport',contracts,env)
    java(jar,'org.interscity.htc.core.modelbinding.ModelCatalogExport',contracts/'models',env)
    scripts=Path(__file__).resolve().parents[2]/'htc-scenarios/scripts/scenario'
    extra=root/'runtime.conf';extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes=[]
    for namespace in args.namespaces:
        scoped=dict(env,HTC_MODEL_NAMESPACE=namespace)
        scenario,expected=prepare(root/namespace,namespace,jar,scripts/'generate_hybrid_scenario.py',scoped)
        output=root/f'run-{namespace}'
        subprocess.run([sys.executable,str(scripts/'run_cluster_validation.py'),'--jar',str(jar),'--simulation',str(scenario),
            '--output',str(output),'--nodes','1','--base-port',str(args.base_port+len(outcomes)*100),'--timeout','90','--extra-config',str(extra)],
            check=True,stdout=subprocess.DEVNULL,env=scoped)
        assert hashlib.sha256(jar.read_bytes()).hexdigest()==jar_digest, 'JAR changed during the integrated run'
        outcomes.append(dict(validate(output,expected),namespace=namespace))
        write(root/'outcomes.json',dict(jar_sha256=jar_digest,outcomes=outcomes))
        print(json.dumps(outcomes[-1]),flush=True)

if __name__=='__main__':main()
