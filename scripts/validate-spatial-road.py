#!/usr/bin/env python3
"""Run native pedestrian/car shared-road checks in MICRO and conservative MESO."""

import argparse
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
read_simulation, write_scenario = walking["read_simulation"], walking["write_scenario"]


def prepare(root, namespace, mode, jar, generator, env):
    walking["prepare"](root, namespace, True, jar, generator, env)
    links_path = root / "data/links_0.json"
    links = json.loads(links_path.read_text())
    link = links[0]
    state = link["data"]["content"]
    origin, destination = state["from"], state["to"]
    topology_path = root / "data/walking-topology.json"
    topology = json.loads(topology_path.read_text())
    topology["surfaces"][0]["area"]["vertices"] = [
        {"x": x, "y": y} for x, y in ((0, 0), (40, 0), (40, 6), (0, 6))]
    write(topology_path, topology)
    digest = next(line for line in java(jar,
        "org.interscity.htc.model.spatial.walking.SpatialTopologyResources", topology_path, env).splitlines()
        if re.fullmatch("[0-9a-f]{64}", line))
    state.update(length=40, lanes=1, capacity=100, speedLimit=72, freeSpeed=72, simulationMode=mode,
        spatial={"config": {"topologyId": "walkway", "topologySha256": digest,
                            "road": {"origin": {"x": 0, "y": 1.5}, "vehicleWidthMeters": 2}}},
        microEntry={"enabled": mode == "MICRO"}, microTimeStep=0.1, microTicksPerGlobalTick=10)
    if mode == "MESO":
        state["mesoCapacity"] = {"flowVehiclesPerHour": 3600, "storageVehicles": 10}
    write(links_path, links)
    city_path = root / "data/city_map.json"
    city = json.loads(city_path.read_text())
    for edge in city["edges"]:
        if edge["label"]["id"] == link["id"]:
            edge["label"]["length"] = edge["weight"] = 40
    write(city_path, city)
    people_path = root / "data/persons_0.json"
    person = json.loads(people_path.read_text())[0]
    plan = person["data"]["content"]["originalPlan"]
    plan[1]["spatial"] = {"linkId": link["id"], "speedMetersPerSecond": 0.1,
        "points": [{"x": 10.5, "y": 1.5}, {"x": 10.5, "y": 4.5}]}
    plan[2]["endTime"]["tick"] = 75
    write(people_path, [person])
    car_id = 900001
    car = {"id": car_id, "typeActor": f"{namespace}.actor.Car",
        "data": {"dataType": f"model.{namespace}.entity.state.CarState", "content": {
            "startTick": 3, "scheduleOnTimeManager": True, "origin": origin, "destination": destination,
            "actorType": "Car", "size": 4.5, "currentNode": origin, "status": "RouteWaiting",
            "precomputedRoute": [{"linkId": link["id"], "nodeId": destination}]}},
        "dependencies": {"from_node": {"id": origin, "classType": f"{namespace}.actor.Node"},
                         "to_node": {"id": destination, "classType": f"{namespace}.actor.Node"}}}
    write(root / "data/cars_0.json", [car])
    simulation = read_simulation(root / "simulation.json")
    simulation.update(endTick=80, duration=80)
    resource = next(r for r in simulation["globalDataSources"] if r["id"] == "walkway")
    resource["sha256"] = hashlib.sha256(topology_path.read_bytes()).hexdigest()
    write_scenario(root / "simulation.json", simulation)
    return root / "simulation.json"


def validate(output, mode):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for path in (output / "reports").rglob("*.jsonl") for line in path.read_text().splitlines()]
    def events(label):
        return [r["data"] for r in rows if r.get("event_type") == label]
    walks, journeys = events("person_walking_completed"), events("journey_completed")
    assert len(walks) == 1 and abs(walks[0]["distance"] - 3) < 1e-8, walks
    assert len(journeys) == 1, journeys
    assert journeys[0]["reached_destination"] and abs(journeys[0]["total_distance"] - 40) < 1e-8, journeys
    progress = events("spatial_walk_progress")
    assert progress and sum(bool(p["completed"]) for p in progress) == 1, progress
    assert not events("person_trip_aborted"), events("person_trip_aborted")
    free_at = min(p["tick"] for p in progress if p["y_m"] >= 3)
    samples = events("micro_update")
    if mode == "MICRO":
        assert samples and any(p["velocity"] < 0.1 for p in samples), samples
        assert all(p["position"] <= 8 + 1e-8 for p in samples if p["tick"] <= free_at), samples
        assert any(p["position"] > 10.5 for p in samples if p["tick"] > free_at), samples
    else:
        assert not samples, samples
        assert events("meso_entry_queued"), "MESO did not wait for pedestrian occupancy"
        admitted = events("meso_capacity_admitted")
        assert len(admitted) == 1 and admitted[0]["tick"] > free_at, admitted
    return {"passed": True, "mode": mode, "completed_walks": 1, "completed_car_journeys": 1,
            "pedestrian_distance_m": walks[0]["distance"], "road_free_tick": free_at,
            "car_distance_m": journeys[0]["total_distance"], "car_arrival_tick": journeys[0]["tick"],
            "pedestrian_arrival_tick": walks[0]["tick"],
            "stopped_micro_samples": sum(p["velocity"] < 0.1 for p in samples),
            "micro_samples": len(samples), "run_directory": str(output)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=25500)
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
    for namespace in ("hybrid", "mobility"):
        for mode in ("MICRO", "MESO"):
            name = f"{namespace}-{mode.lower()}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, jar, scripts / "generate_hybrid_scenario.py", scoped)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
                "--simulation", str(scenario), "--output", str(output), "--nodes", "1",
                "--base-port", str(args.base_port + 100 * len(outcomes)), "--timeout", "90", "--extra-config", str(config)],
                check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, mode), namespace=namespace))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
