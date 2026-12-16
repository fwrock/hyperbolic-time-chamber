#!/usr/bin/env python3
"""Exercise atomic native Car passage through a pedestrian-controlled Node."""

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

walking = runpy.run_path(str(Path(__file__).with_name("validate-spatial-walking.py")))
write, java = walking["write"], walking["java"]


def prepare(root, namespace, mode, jar, generator, env):
    walking["prepare"](root, namespace, True, jar, generator, env, transfer=True)
    links_path = root / "data/links_0.json"
    links = json.loads(links_path.read_text())
    a = links[0]
    origin, junction = a["data"]["content"]["from"], a["data"]["content"]["to"]
    b = next(item for item in links if item["data"]["content"]["from"] == junction
             and item["data"]["content"]["to"] != origin)
    destination = b["data"]["content"]["to"]
    connector_id, car_id = 900002, 900001
    topology_path = root / "data/walking-topology.json"
    topology = json.loads(topology_path.read_text())
    topology["surfaces"] = [
        {"id": name, "owner": {"kind": kind, "id": entity_id},
         "area": {"vertices": [{"x": x, "y": y} for x, y in ((low, 0), (high, 0), (high, 6), (low, 6))]}}
        for name, kind, entity_id, low, high in (("approach", "Link", a["id"], 0, 20),
            ("junction", "Node", junction, 20, 30), ("exit", "Link", b["id"], 30, 50))]
    write(topology_path, topology)
    digest = next(line for line in java(jar,
        "org.interscity.htc.model.spatial.walking.SpatialTopologyResources", topology_path, env).splitlines()
        if re.fullmatch("[0-9a-f]{64}", line))
    for link, x in ((a, 0), (b, 30)):
        state = link["data"]["content"]
        state.update(length=20, lanes=1, capacity=100, speedLimit=72, freeSpeed=72,
            simulationMode=mode, microTimeStep=0.1, microTicksPerGlobalTick=10,
            microEntry={"enabled": mode == "MICRO"},
            spatial={"config": {"topologyId": "walkway", "topologySha256": digest,
                "road": {"origin": {"x": x, "y": 1.5}, "vehicleWidthMeters": 2}}})
        if mode == "MESO":
            state["mesoCapacity"] = {"flowVehiclesPerHour": 3600, "storageVehicles": 10}
    connector = copy.deepcopy(a)
    connector["id"] = connector_id
    connector["data"]["content"] = dict(startTick=0, **{
        "from": junction, "to": junction, "length": 10, "lanes": 1, "capacity": 1,
        "speedLimit": 36, "freeSpeed": 36, "simulationMode": "MICRO", "microTimeStep": 0.1,
        "microTicksPerGlobalTick": 10, "microEntry": {"enabled": True},
        "junctionGeometry": {"nodeId": junction, "incomingLinkId": a["id"], "outgoingLinkId": b["id"],
            "lengthMeters": 10, "speedLimitMps": 10, "atomicTransfer": True,
            "shape": [{"x": 20, "y": 1.5}, {"x": 30, "y": 1.5}]}})
    connector["dependencies"] = {"from_node": {"id": junction, "classType": f"{namespace}.actor.Node"},
                                 "to_node": {"id": junction, "classType": f"{namespace}.actor.Node"}}
    links.append(connector)
    write(links_path, links)
    nodes_path = root / "data/nodes_0.json"
    nodes = json.loads(nodes_path.read_text())
    node = next(n for n in nodes if n["id"] == junction)["data"]["content"]
    node["links"].append(connector_id)
    node.update(simulationMode="MICRO", junctionMovements=[{"incomingLinkId": a["id"],
        "outgoingLinkId": b["id"], "connectorLinkId": connector_id}],
        spatial={"config": {"topologyId": "walkway", "topologySha256": digest,
            "junction": [{"connectorLinkId": connector_id, "envelope": {"kind": "vehicle",
                "pose": {"position": {"x": 25, "y": 1.5}}, "lengthMeters": 10, "widthMeters": 2}}]}})
    write(nodes_path, nodes)
    city_path = root / "data/city_map.json"
    city = json.loads(city_path.read_text())
    for edge in city["edges"]:
        if edge["label"]["id"] in (a["id"], b["id"]):
            edge["label"]["length"] = edge["weight"] = 20
    city["edges"].append({"source_id": junction, "target_id": junction, "weight": 10,
        "label": {"id": connector_id, "resourceId": str(connector_id), "classType": f"{namespace}.actor.Link", "length": 10}})
    write(city_path, city)
    people_path = root / "data/persons_0.json"
    person = json.loads(people_path.read_text())[0]
    plan = person["data"]["content"]["originalPlan"]
    plan[1]["spatial"] = {"linkId": a["id"], "speedMetersPerSecond": 1,
        "points": [{"x": 0.5, "y": 4.5}, {"x": 19.5, "y": 4.5}], "continuation": [
            {"domain": {"kind": "Node", "id": junction}, "points": [{"x": x, "y": y} for x, y in
                ((20.5, 4.5), (24.5, 4.5), (24.5, 0.5), (29.5, 0.5))]},
            {"domain": {"kind": "Link", "id": b["id"]}, "points": [{"x": 30.5, "y": 0.5}, {"x": 49.5, "y": 0.5}]}]}
    plan[2]["endTime"]["tick"] = 110
    write(people_path, [person])
    car = {"id": car_id, "typeActor": f"{namespace}.actor.Car",
        "data": {"dataType": f"model.{namespace}.entity.state.CarState", "content": {
            "startTick": 27, "scheduleOnTimeManager": True, "origin": origin, "destination": destination,
            "actorType": "Car", "size": 4.5, "currentNode": origin, "status": "RouteWaiting",
            "precomputedRoute": [{"linkId": link["id"], "nodeId": link["data"]["content"]["to"]} for link in (a, b)]}},
        "dependencies": {"from_node": {"id": origin, "classType": f"{namespace}.actor.Node"},
                         "to_node": {"id": destination, "classType": f"{namespace}.actor.Node"}}}
    write(root / "data/cars_0.json", [car])
    simulation = walking["read_simulation"](root / "simulation.json")
    simulation.update(endTick=120, duration=120)
    next(r for r in simulation["globalDataSources"] if r["id"] == "walkway")["sha256"] = hashlib.sha256(topology_path.read_bytes()).hexdigest()
    walking["write_scenario"](root / "simulation.json", simulation)
    write(root / "expected.json", {"approach": a["id"], "exit": b["id"], "connector": connector_id})
    return root / "simulation.json"


def validate(output, expected):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for path in (output / "reports").rglob("*.jsonl") for line in path.read_text().splitlines()]
    def events(label): return [r["data"] for r in rows if r.get("event_type") == label]
    walks, journeys = events("person_walking_completed"), events("journey_completed")
    assert len(walks) == 1 and walks[0]["distance"] == 53, walks
    assert len(journeys) == 1 and journeys[0]["reached_destination"] and journeys[0]["total_distance"] == 50, journeys
    grants = events("junction_connector_admitted")
    assert len(grants) == 1, grants
    node_progress = [p for p in events("spatial_walk_progress") if p["section_index"] == 1]
    connector_entries = [p for p in events("enter_micro_link") if p["link_id"] == expected["connector"]]
    connector_exits = [p for p in events("leave_micro_link") if p["link_id"] == expected["connector"]]
    assert len(connector_entries) == len(connector_exits) == 1, (connector_entries, connector_exits)
    assert connector_entries[0]["tick"] >= grants[0]["tick"], (grants, connector_entries)
    first_road_tick = min(p["tick"] for p in node_progress if p["y_m"] < 3)
    if first_road_tick <= grants[0]["tick"]:
        assert grants[0]["tick"] > max(p["tick"] for p in node_progress), (grants, node_progress)
        yielding = "vehicle"
    else:
        occupied = [p for p in node_progress if connector_entries[0]["tick"] <= p["tick"] <= connector_exits[0]["tick"]]
        assert occupied and all(p["y_m"] >= 3 for p in occupied), occupied
        assert first_road_tick > connector_exits[0]["tick"], (connector_exits, node_progress)
        assert any(p["distance_m"] == previous["distance_m"] for previous, p in zip(node_progress, node_progress[1:])
                   if p["tick"] >= grants[0]["tick"]), node_progress
        yielding = "pedestrian"
    assert not events("person_trip_aborted"), events("person_trip_aborted")
    return {"passed": True, "car_distance_m": 50, "pedestrian_distance_m": 53,
        "yielding_party": yielding, "node_grant_tick": grants[0]["tick"], "car_arrival_tick": journeys[0]["tick"],
        "pedestrian_arrival_tick": walks[0]["tick"], "run_directory": str(output)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=24500)
    parser.add_argument("--namespaces", nargs="+", choices=("hybrid", "mobility"), default=["hybrid", "mobility"])
    args = parser.parse_args()
    jar, root = args.jar.resolve(), args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    engine = Path(__file__).resolve().parents[1]
    scripts = engine.parent / "htc-scenarios/scripts/scenario"
    contracts = root / "contracts"
    env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    java(jar, "org.interscity.htc.core.util.scenario.ScenarioContractExport", contracts, env)
    java(jar, "org.interscity.htc.core.modelbinding.ModelCatalogExport", contracts / "models", env)
    os.environ["HTC_CONFIGURATION_SCHEMAS_DIR"] = str(contracts)
    config = root / "runtime.conf"
    config.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n'
                      'htc.report-manager.kafka.micro-update-report-every=1\n')
    outcomes = []
    for namespace in args.namespaces:
        for mode in ("MICRO", "MESO"):
            name = f"{namespace}-{mode.lower()}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, jar, scripts / "generate_hybrid_scenario.py", scoped)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
                "--simulation", str(scenario), "--output", str(output), "--nodes", "1",
                "--base-port", str(args.base_port + 100 * len(outcomes)), "--timeout", "90", "--extra-config", str(config)],
                check=True, stdout=subprocess.DEVNULL, env=scoped)
            expected = json.loads((root / name / "expected.json").read_text())
            outcomes.append(dict(validate(output, expected), namespace=namespace, road_mode=mode, connector_mode="MICRO"))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
