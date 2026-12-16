#!/usr/bin/env python3
"""HAR presence -> road restriction/car delay and shared protest counts -> station close/reopen."""
import argparse
import copy
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys

integrated=runpy.run_path(str(Path(__file__).with_name('validate-har-integrated.py')))
write,java=integrated['write'],integrated['java']
WORLD,RETURNER,CAPTURED,PEER=(integrated[k] for k in ('WORLD','RETURNER','CAPTURED','PEER'))
CAR,STATION,OPERATOR=900010,900011,900012


def prepare(root,namespace,mode,coupled,jar,generator,env):
    scenario,expected=integrated['prepare'](root,namespace,jar,generator,env)
    simulation=integrated['participation']['read_simulation'](scenario)
    link_path=root/'data/links_0.json';links=json.loads(link_path.read_text())
    road=next(l for l in links if l['data']['content']['from']==expected['site'] and l['data']['content']['to']==4)
    state=road['data']['content']
    state.update(length=20,lanes=1,capacity=20,speedLimit=36,freeSpeed=36,simulationMode=mode,
        dynamicDisruptionConfig=dict(enabled=True,allowedSources=[dict(id=WORLD,classType='civil.actor.CivilEnvironment')]),
        protest=dict(environmentId=WORLD))
    if mode=='MICRO':state.update(microTimeStep=0.1,microTicksPerGlobalTick=10,microEntry=dict(enabled=True))
    write(link_path,links)
    city_path=root/'data/city_map.json';city=json.loads(city_path.read_text())
    next(edge for edge in city['edges'] if int(edge['label']['id'])==road['id']).update(weight=20)
    next(edge for edge in city['edges'] if int(edge['label']['id'])==road['id'])['label']['length']=20
    write(city_path,city)
    people_path=root/'data/civil_people.json';people=json.loads(people_path.read_text())
    peer=next(p['data']['content'] for p in people if p['id']==PEER)
    peer['civil']['config'].update(enabled=True,behavior='Scheduled',plannedParticipation=True,participationTick=4,
        evaluationIntervalTicks=1,evaluationEndTick=12,destinationNodeId=expected['site'],participationDurationTicks=75,
        environment=dict(id=WORLD),keepAliveAfterPlan=False,
        spatialWalking=dict(topology=peer['spatialVision']['topology'],speedMetersPerSecond=1.4,destinationPoint=dict(x=7.875,y=3.875)))
    write(people_path,people)
    environment_path=root/'data/civil_environment.json';rows=json.loads(environment_path.read_text())
    environment=rows[0]['data']['content']
    environment.update(roadCoupling=dict(enabled=coupled,intervalTicks=1,beginTick=0,endTick=80,
        activationDelayTicks=1,leaseTicks=100,rules=[dict(id='har-site',nodeIds=[expected['site']],targets=[dict(linkId=road['id'])],
            activationCount=3,clearanceCount=2,restriction=dict(cause='Demonstration',closeEntry=True))]),
        protestCoupling=dict(links=[dict(linkId=road['id'],nodeIds=[expected['site']])],intervalTicks=1,beginTick=0,endTick=90))
    write(environment_path,rows)
    def source(name,cls,dtype,ident,content):
        path=root/'data'/name
        write(path,[dict(id=ident,typeActor=cls,creationType='LoadBalancedDistributed',data=dict(dataType=dtype,content=content))])
        simulation['actorsDataSources']=[s for s in simulation['actorsDataSources'] if s['id']!=path.stem]
        simulation['actorsDataSources'].append(dict(id=path.stem,classType=cls,creationType='LoadBalancedDistributed',loadingStrategy='EAGER',
            entityLifecycle='STATIC',dataSource=dict(sourceType='json',info=dict(path=str(path)))))
    tiny=runpy.run_path(str(generator.with_name('generate_tiny_validation_scenario.py')))
    car=tiny['car_actor'](CAR,expected['site'])['data']['content']
    car.update(startTick=25,scheduleOnTimeManager=True,origin=expected['site'],destination=4,status='Start',
        currentSimulationMode=mode,precomputedRoute=[dict(linkId=road['id'],nodeId=4)])
    source('har_traffic.json',f'{namespace}.actor.Car',f'model.{namespace}.entity.state.CarState',CAR,car)
    service=dict(lineId='har-fixture',direction='outbound')
    binding=dict(stationManagerId=OPERATOR,services=[dict(service=service,operatorId=OPERATOR,dispatch=False)])
    station=dict(startTick=0,name='HAR nearby station',nodeId=expected['site'],terminal=False,garage=False,
        lines={'har-fixture':dict(interval=1000)},subways={},linesRoute={},railBinding=binding)
    source('har_station.json',f'{namespace}.actor.SubwayStation',f'model.{namespace}.entity.state.SubwayStationState',STATION,station)
    operator=dict(startTick=0,evaluationIntervalTicks=1,lines=['har-fixture'],
        stations=[dict(stationId=STATION,managesStation=True,services=[service],dispatchServices=[])],
        protestPolicies=[dict(stationId=STATION,accessNodeIds=[expected['site']],radiusMeters=20,threshold=3 if coupled else 4,linkIds=[road['id']])])
    source('har_operator.json',f'{namespace}.actor.RailServiceManager','model.rail.entity.state.RailServiceManagerState',OPERATOR,operator)
    integrated['participation']['write_scenario'](scenario,simulation)
    expected.update(traffic_link=road['id'],traffic_mode=mode,coupled=coupled,car=CAR,station=STATION,operator=OPERATOR,
        station_threshold=3 if coupled else 4,registered_urban_participants=3)
    write(root/'expectations.json',expected)
    return scenario,expected


def validate(output,e,baseline):
    # The complete behavior/capture/routine oracle must also hold when external impacts are enabled.
    result=integrated['validate'](output,e)
    rows=[json.loads(line) for p in (output/'reports').rglob('*.jsonl') for line in p.read_text().splitlines()]
    def events(label):return [r['data'] for r in rows if r.get('event_type')==label]
    capture=result['capture_tick']
    counts=sorted(events('link_protest_count'),key=lambda d:d['tick'])
    assert counts and max(c['protest_count'] for c in counts)==3,counts
    before=[c for c in counts if c['tick']<=capture]
    after=[c for c in counts if c['tick']>capture]
    assert before[-1]['protest_count']==3 and after and after[0]['protest_count']==2,(capture,counts)
    assert after[0]['tick']==capture+1,(capture,after)
    assert counts[-1]['protest_count']==0,counts
    failed=events('rail_shared_publication_failed')+events('rail_protest_observation_incomplete')
    # Initial loading may precede the first link publication; after registration all observations must be available.
    assert not events('rail_shared_publication_failed') and not [d for d in events('rail_protest_observation_incomplete') if d['tick']>0],failed
    registered=events('rail_station_registration')
    assert len(registered)==1 and registered[0]['status']=='Registered',registered
    commands=sorted(events('rail_station_restriction_changed'),key=lambda d:d['tick'])
    assert not [d for d in events('civil_road_update_result') if not d['accepted']],events('civil_road_update_result')
    arrivals=[d for d in events('journey_completed') if int(d.get('car_id',-1))==CAR]
    assert len(arrivals)==1 and arrivals[0]['reached_destination'] and abs(arrivals[0]['total_distance']-20)<1e-8,arrivals
    assert arrivals[0].get('completion_reason') not in ('teleported','simulation_time_exceeded'),arrivals
    denied=[d for d in events('link_disruption_entry_denied') if int(d['vehicle_id'])==CAR]
    assert bool(denied)==e['coupled'],denied
    updates=events('link_owned_disruption_updated')
    if e['coupled']:
        activated=[u for u in updates if u['active']];cleared=[u for u in updates if not u['active']]
        assert activated and len(cleared)==1,(activated,cleared)
        assert activated[0]['effective_tick']<25 and capture<cleared[0]['effective_tick']<53,(capture,updates)
        assert len(commands)==2 and commands[0]['closed'] and not commands[1]['closed'],commands
        assert commands[0]['tick']<capture and capture<commands[1]['tick']<53,(capture,commands)
        assert arrivals[0]['tick']>=cleared[0]['effective_tick'] and arrivals[0]['tick']>baseline['car_arrival_tick'],(arrivals,baseline,cleared)
        assert arrivals[0]['tick']<max(u['valid_until_tick'] for u in activated),arrivals
    else:
        assert not updates and not commands,(updates,commands)
    assert all(c.get('status')=='Applied' for c in events('rail_station_command_result')),events('rail_station_command_result')
    result.update(car_arrival_tick=arrivals[0]['tick'],car_distance_m=20,
        protest_counts=[dict(tick=c['tick'],count=c['protest_count']) for c in counts],
        capture_presence_clear_tick=after[0]['tick'],road_updates=len(updates),
        road_clearance_tick=next((u['effective_tick'] for u in updates if not u['active']),None),
        denied_entries=len(denied),station_commands=commands,station_reopened_tick=next((c['tick'] for c in commands if not c['closed']),None),
        car_delay_ticks=arrivals[0]['tick']-baseline['car_arrival_tick'] if baseline else 0)
    return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',required=True,type=Path);parser.add_argument('--output-root',required=True,type=Path)
    parser.add_argument('--broker',required=True);parser.add_argument('--base-port',type=int,default=26500)
    parser.add_argument('--namespaces',nargs='+',choices=('hybrid','mobility'),default=('hybrid','mobility'))
    parser.add_argument('--road-modes',nargs='+',choices=('MESO','MICRO'),default=('MESO','MICRO'))
    args=parser.parse_args();root=args.output_root.resolve();jar=args.jar.resolve();root.mkdir(parents=True,exist_ok=False)
    digest=hashlib.sha256(jar.read_bytes()).hexdigest()
    contracts=root/'contracts';env=dict(os.environ,HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts));os.environ['HTC_CONFIGURATION_SCHEMAS_DIR']=str(contracts)
    java(jar,'org.interscity.htc.core.util.scenario.ScenarioContractExport',contracts,env)
    java(jar,'org.interscity.htc.core.modelbinding.ModelCatalogExport',contracts/'models',env)
    scripts=Path(__file__).resolve().parents[2]/'htc-scenarios/scripts/scenario'
    outcomes=[]
    for namespace in args.namespaces:
        for mode in args.road_modes:
            baseline=None
            for coupled in (False,True):
                name=f'{namespace}-{mode.lower()}-'+('coupled' if coupled else 'baseline')
                scoped=dict(env,HTC_MODEL_NAMESPACE=namespace,HTC_SHARED_STATE_ENABLED='true',HTC_SHARED_STATE_KAFKA_BROKERS=args.broker,
                    HTC_SHARED_STATE_TOPIC='htc.har.urban.'+name+'.'+root.name)
                scenario,expected=prepare(root/name,namespace,mode,coupled,jar,scripts/'generate_hybrid_scenario.py',scoped)
                extra=root/f'{name}.conf'
                extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n'
                    'htc.shared-state.enabled=true\nhtc.mobility.micro-delegated-scheduling=false\n')
                output=root/f'run-{name}'
                subprocess.run([sys.executable,str(scripts/'run_cluster_validation.py'),'--jar',str(jar),'--simulation',str(scenario),
                    '--output',str(output),'--nodes','1','--base-port',str(args.base_port+100*len(outcomes)),'--timeout','90','--extra-config',str(extra)],
                    check=True,stdout=subprocess.DEVNULL,env=scoped)
                outcome=validate(output,expected,baseline)
                if baseline is None:baseline=outcome
                outcomes.append(dict(outcome,namespace=namespace,road_mode=mode,coupled=coupled))
                assert hashlib.sha256(jar.read_bytes()).hexdigest()==digest,'JAR changed during validation'
                write(root/'outcomes.json',dict(jar_sha256=digest,outcomes=outcomes))
                print(json.dumps({k:v for k,v in outcomes[-1].items() if k not in ('returner_transitions','captured_transitions','station_commands','protest_counts')}),flush=True)

if __name__=='__main__':main()
