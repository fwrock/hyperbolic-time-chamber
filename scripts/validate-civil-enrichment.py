#!/usr/bin/env python3
"""Run production civil enrichment of generated JSON/SQLite scenarios with the real TM."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

PLATFORM = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(PLATFORM / "htc-locations"))
from htc_locations.actor_storage import converter, iter_actors
from htc_locations.civil_enrichment import apply_enrichment, plan_enrichment, sha256
from htc_locations.scenario_bundle import read_simulation, write_scenario


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n")


def java(jar, main, path, env):
    return subprocess.run(["java", "-cp", str(jar), main, str(path)], env=env,
                          check=True, capture_output=True, text=True).stdout


def prepare(root, namespace, storage, profile, jar, env):
    scripts = PLATFORM / "htc-scenarios/scripts/scenario"
    subprocess.run([sys.executable, str(scripts / "generate_hybrid_scenario.py"), "--output-dir", str(root),
        "--rows", "2", "--cols", "2", "--num-persons", "3", "--num-cars", "0", "--num-bicycles", "0",
        "--num-motorcycles", "0", "--num-bus-lines", "0", "--num-subway-lines", "0", "--micro-count", "0",
        "--num-activities", "2", "--model", namespace], env=env, check=True, stdout=subprocess.DEVNULL)
    flat = read_simulation(root / "simulation.json")
    flat.update(endTick=160, duration=160)
    flat["settings"]["htc.routing.use-dynamic-weights"] = False
    flat["settings"]["htc.routing.cache-strategy"] = "disabled"
    nodes_path, links_path = root / "data/nodes_0.json", root / "data/links_0.json"
    nodes, links = json.loads(nodes_path.read_text()), json.loads(links_path.read_text())
    first = links[0]
    origin, site = first["data"]["content"]["from"], first["data"]["content"]["to"]
    reverse = next(l for l in links if l["data"]["content"]["from"] == site and l["data"]["content"]["to"] == origin)
    positions = {origin:(1, 1),site:(8, 1)}
    for i, n in enumerate(n for n in nodes if n["id"] not in positions):
        positions[n["id"]] = (1 + i * 7, 8)
    for node in nodes:
        x, y = positions[node["id"]]
        node["data"]["content"].update(longitude=x, latitude=y)
    for link in links:
        link["data"]["content"].update(length=7, speedLimit=36, freeSpeed=36)
    city_path = Path(flat["cityMapFile"])
    city = json.loads(city_path.read_text())
    for node in city["nodes"]:
        node["longitude"], node["latitude"] = positions[int(node["id"])]
    for edge in city["edges"]:
        edge["weight"] = 7
        edge["label"]["length"] = 7
    write(city_path, city)
    people_path = root / "data/persons_0.json"
    people = json.loads(people_path.read_text())
    ids = [int(p["id"]) for p in people]
    def activity(label, node, end, **extra):
        return dict(kind="Activity", activityType=label, nodeId=node, endTime=dict(kind="AtTick", tick=end), **extra)
    for person in people:
        person["data"]["content"]["originalPlan"] = [activity("home", origin, 120), activity("work", origin, 140)]
        if int(person["id"]) == ids[0] and storage == "sqlite":
            person["data"]["content"]["originalPlan"] = [activity("home", origin, 30),
                dict(kind="WalkLeg", originNodeId=origin, destinationNodeId=site),
                activity("demonstration", site, 60, eventId="validation-march"),
                dict(kind="WalkLeg", originNodeId=site, destinationNodeId=origin), activity("work", origin, 140)]
    config = dict(format="htc.civil-enrichment.v1", profile=profile, seed=42,
        event=dict(id="validation-march", node_id=site, start_tick=20, end_tick=50),
        selection=dict(participants=dict(ids=[ids[0]]),eligible=dict(ids=[ids[1]])),
        coordinates=dict(kind="metric"), timing=dict(distribution=dict(mean_offset_ticks=0,stddev_ticks=0),speed_mps=1.4),
        eligible_policy=dict(kind="Probability",probabilityPerEvaluation=0,seed=42),
        environment=dict(id=900000001,state=dict(legitimacy=0,arrestsEnabled=False)), parameters=dict(evaluationIntervalTicks=1))
    if profile == "Lemos2015":
        config["parameters"]["lemos"] = dict(initialLegitimacy=0,mode="None",individual=dict(hardship=1,riskAversion=0))
    else:
        topology = dict(version=1,coordinateSystem="local-metric:enrichment-validation",grid=dict(origin=dict(x=0,y=0),cellSizeMeters=0.5),surfaces=[])
        for label, kind, ident, left, right in [("origin","Node",origin,0,2),("corridor","Link",first["id"],2,6),("site","Node",site,6,10)]:
            topology["surfaces"].append(dict(id=label,owner=dict(kind=kind,id=ident),area=dict(vertices=[
                dict(x=left,y=0),dict(x=right,y=0),dict(x=right,y=2),dict(x=left,y=2)])))
        path = root / "data/physical.json"
        write(path, topology)
        digest = next(l for l in java(jar,"org.interscity.htc.model.spatial.walking.SpatialTopologyResources",path,env).splitlines() if re.fullmatch("[0-9a-f]{64}",l))
        reference = dict(topologyId="physical",topologySha256=digest)
        flat.setdefault("globalDataSources",[]).append(dict(id="physical",loader="spatial-topology",sha256=sha256(path),
            dataSource=dict(sourceType="json",info=dict(path=str(path)))))
        next(m for m in flat["modelInstances"] if "mobility" in m["namespaces"]).setdefault("resources",{})["spatialTopology"]="physical"
        for node in nodes:
            if node["id"] in (origin,site):
                node["data"]["content"]["spatial"]=dict(config=reference)
        first["data"]["content"]["spatial"]=dict(config=reference)
        config["parameters"].update(harRuntime=dict(arrestScale=2.3,riskFormula="Continuous",startTick=1,endTick=100,
            individual=dict(grievance=0,riskAversion=1)),spatialWalking=dict(topology=reference,speedMetersPerSecond=1.4,
                linkAliases=[dict(routeLinkId=reverse["id"],physicalLinkId=first["id"])],destinationPoint=dict(x=8.75,y=1.25)))
        config["person_parameters"]=dict(spatialVision=dict(topology=reference,rangeMeters=5))
    write(nodes_path,nodes)
    write(links_path,links)
    write(people_path,people)
    if storage == "sqlite":
        for source in flat["actorsDataSources"]:
            path = Path(source["dataSource"]["info"]["path"])
            db = path.with_suffix(".db")
            converter().actor_simulation_json_to_db(str(path),str(db))
            path.unlink()
            source["dataSource"]["sourceType"]="sqlite"
            source["dataSource"]["info"]["path"]=str(db)
        db = city_path.with_suffix(".db")
        converter().city_map_json_to_db(str(city_path),str(db))
        city_path.unlink()
        flat["cityMapFile"]=str(db)
    write_scenario(root / "simulation.json",flat)
    return config, ids


def validate(output, ids, profile):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for p in (output / "reports").rglob("*.jsonl") for line in p.read_text().splitlines()]
    def events(label, ident=None):
        return [r["data"] for r in rows if r.get("event_type")==label and
                (ident is None or str(r["data"].get("person_id"))==str(ident))]
    for label in ("civil_route_unavailable","civil_return_unavailable","person_trip_aborted","har_runtime_suspended"):
        assert not events(label),(label,events(label))
    transitions = sorted(events("civil_transition",ids[0]),key=lambda r:r["tick"])
    assert [t["phase"] for t in transitions]==["Outbound","Present","Returning","Completed"],transitions
    assert next(t["tick"] for t in transitions if t["phase"]=="Returning")==50,transitions
    assert not events("civil_adhesion_accepted",ids[1]),events("civil_adhesion_accepted",ids[1])
    assert not events("civil_transition",ids[1]),events("civil_transition",ids[1])
    starts = [d for d in events("person_activity_start",ids[0]) if d.get("activity_type")=="civil_participation"]
    assert len(starts)==1 and starts[0].get("event_id")=="validation-march",starts
    completed = events("person_schedule_complete")
    assert {int(d["person_id"]) for d in completed}==set(ids),completed
    if profile=="HAR":
        assert events("har_runtime_step",ids[0]),"HAR participation never reached its native cycle"
    return dict(passed=True,transitions=transitions,participation_activities=len(starts),completed_people=len(completed),
                eligible_adhered=False,har_cycles=len(events("har_runtime_step",ids[0])))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar",required=True,type=Path)
    parser.add_argument("--output-root",required=True,type=Path)
    parser.add_argument("--base-port",type=int,default=28600)
    parser.add_argument("--namespaces",nargs="+",default=["hybrid","mobility"],choices=["hybrid","mobility"])
    parser.add_argument("--formats",nargs="+",default=["json","sqlite"],choices=["json","sqlite"])
    parser.add_argument("--profiles",nargs="+",default=["Lemos2015","HAR"],choices=["Lemos2015","HAR"])
    args=parser.parse_args();root=args.output_root.resolve();root.mkdir(parents=True,exist_ok=False)
    jar=args.jar.resolve();jar_hash=sha256(jar);contracts=root/"contracts"
    env=dict(os.environ,HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts));os.environ["HTC_CONFIGURATION_SCHEMAS_DIR"]=str(contracts)
    java(jar,"org.interscity.htc.core.util.scenario.ScenarioContractExport",contracts,env)
    java(jar,"org.interscity.htc.core.modelbinding.ModelCatalogExport",contracts/"models",env)
    extra=root/"runtime.conf";extra.write_text('htc.runtime.mode="single-node"\n')
    outcomes=[]
    for namespace in args.namespaces:
        for storage in args.formats:
            for profile in args.profiles:
                name=f"{namespace}-{storage}-{profile}"
                scoped=dict(env,HTC_MODEL_NAMESPACE=namespace)
                source=root/name/"input";source.parent.mkdir(parents=True)
                config,ids=prepare(source,namespace,storage,profile,jar,scoped)
                write(root/name/"civil-config.json",config)
                before={str(p.relative_to(source)):sha256(p) for p in source.rglob("*") if p.is_file()}
                target=root/name/"enriched"
                apply_enrichment(source,config,target,jar=jar)
                assert before=={str(p.relative_to(source)):sha256(p) for p in source.rglob("*") if p.is_file()},"original package modified"
                report=json.loads((target/"civil-enrichment-plan.json").read_text())
                assert report["native_preflight"]["performed"] and report["population_before"]==report["population_after"]==3
                assert bool(report["people"][0]["replaced_activity"])==(storage=="sqlite")
                output=root/name/"run"
                subprocess.run([sys.executable,str(PLATFORM/"htc-scenarios/scripts/scenario/run_cluster_validation.py"),
                    "--jar",str(jar),"--simulation",str(target/"simulation.json"),"--output",str(output),"--nodes","1",
                    "--base-port",str(args.base_port+100*len(outcomes)),"--timeout","90","--extra-config",str(extra)],
                    check=True,stdout=subprocess.DEVNULL,env=scoped)
                assert sha256(jar)==jar_hash,"JAR changed during validation"
                outcome=dict(validate(output,ids,profile),namespace=namespace,format=storage,profile=profile,
                    existing_activity_replaced=storage=="sqlite",native_preflight=report["native_preflight"])
                outcomes.append(outcome);write(root/"outcomes.json",dict(jar_sha256=jar_hash,outcomes=outcomes))
                print(json.dumps(outcome),flush=True)


if __name__=="__main__":
    main()
