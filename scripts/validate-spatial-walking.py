#!/usr/bin/env python3
"""Run bounded native legacy, physical and Link-Node-Link walking scenarios."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "htc-locations"))
from htc_locations.scenario_bundle import read_simulation, write_scenario


def write(path, value):
    path.write_text(json.dumps(value, indent=2) + "\n")


def java(jar, main, argument, env):
    return subprocess.check_output([
        "java", "--add-opens=java.base/java.lang=ALL-UNNAMED", "-cp", str(jar), main, str(argument)
    ], env=env, text=True)


def prepare(root, namespace, physical, jar, generator, env, transfer=False, signal=False):
    subprocess.run([sys.executable, str(generator), "--output-dir", str(root), "--model", namespace,
        "--rows", "2", "--cols", "2", "--num-persons", "2", "--num-cars", "0",
        "--num-bicycles", "0", "--num-motorcycles", "0", "--num-bus-lines", "0",
        "--num-subway-lines", "0", "--micro-count", "0", "--num-activities", "2"],
        check=True, stdout=subprocess.DEVNULL, env=env)
    links_path = root / "data/links_0.json"
    links = json.loads(links_path.read_text())
    link = links[0]
    link_id = link["id"]
    state = link["data"]["content"]
    origin, destination = state["from"], state["to"]
    junction = destination
    second = None
    if transfer:
        second = next(item for item in links if item["data"]["content"]["from"] == junction
                      and item["data"]["content"]["to"] != origin)
        destination = second["data"]["content"]["to"]
    state.update(length=4, sidewalk={"enabled": True, "width": 3, "gap": 0})
    topology = {"version": 1, "coordinateSystem": "local-metric:walking-validation",
        "grid": {"origin": {"x": 0, "y": 0}, "cellSizeMeters": 1},
        "surfaces": [{"id": "walkway", "owner": {"kind": "Link", "id": link_id},
            "area": {"vertices": [{"x": 0, "y": 0}, {"x": 8, "y": 0},
                {"x": 8, "y": 3}, {"x": 0, "y": 3}]}}]}
    if transfer:
        domains = [("Link", link_id), ("Node", junction), ("Link", second["id"])]
        topology["surfaces"] = [
            {"id": f"section-{i}", "owner": {"kind": kind, "id": entity_id},
             "area": {"vertices": [{"x": i * 3, "y": 0}, {"x": i * 3 + 3, "y": 0},
                                   {"x": i * 3 + 3, "y": 3}, {"x": i * 3, "y": 3}]}}
            for i, (kind, entity_id) in enumerate(domains)]
    topology_path = root / "data/walking-topology.json"
    write(topology_path, topology)
    digest_lines = java(jar, "org.interscity.htc.model.spatial.walking.SpatialTopologyResources",
                        topology_path, env).splitlines()
    topology_hash = next(line for line in digest_lines if re.fullmatch("[0-9a-f]{64}", line))
    if physical:
        state.update(lanes=0, capacity=0, simulationMode="MESO",
            spatial={"config": {"topologyId": "walkway", "topologySha256": topology_hash}})
    if transfer:
        state["length"] = 2
        second["data"]["content"].update(length=2, lanes=0, capacity=0, simulationMode="MESO",
            sidewalk={"enabled": True, "width": 3, "gap": 0}, spatial=state["spatial"])
        nodes_path = root / "data/nodes_0.json"
        nodes = json.loads(nodes_path.read_text())
        node = next(item for item in nodes if item["id"] == junction)
        node["data"]["content"]["spatial"] = state["spatial"]
        if signal:
            signal_id, phase_id = 900001, 900002
            node["data"]["content"].update(connections={str(second["id"]): {"id": phase_id}},
                approachConnections={str(link_id): {"id": phase_id}})
            signals = [{"id": signal_id, "typeActor": f"{namespace}.actor.TrafficSignal",
                "data": {"dataType": f"model.{namespace}.entity.state.TrafficSignalState", "content": {
                    "startTick": 0, "cycleDuration": 100, "offset": 0, "nodes": [junction],
                    "phases": [{"origin": phase_id, "greenStart": 12, "greenDuration": 80, "state": "Red"}],
                    "signalStates": {str(phase_id): {"state": "Green", "remainingTime": 12, "nextTick": 12}}}},
                "dependencies": {str(junction): {"id": junction, "classType": f"{namespace}.actor.Node"}}}]
            write(root / "data/traffic_signals_0.json", signals)
        write(nodes_path, nodes)
    write(links_path, links)
    city_path = root / "data/city_map.json"
    city = json.loads(city_path.read_text())
    for edge in city["edges"]:
        edge["label"]["length"] = 4
        edge["weight"] = 4
    write(city_path, city)
    people_path = root / "data/persons_0.json"
    people = json.loads(people_path.read_text())
    assert len(people) == 2, len(people)
    for person in people:
        leg = {"kind": "WalkLeg", "originNodeId": origin, "destinationNodeId": destination,
               "precomputedRoute": [[link_id, destination]]}
        if physical:
            leg["spatial"] = {"linkId": link_id, "points": [{"x": 0.5, "y": 0.5}, {"x": 4.5, "y": 0.5}],
                              "speedMetersPerSecond": 1}
        if transfer:
            leg["precomputedRoute"] = [[link_id, junction], [second["id"], destination]]
            leg["spatial"]["points"][-1]["x"] = 2.5
            leg["spatial"]["continuation"] = [
                {"domain": {"kind": kind, "id": entity_id},
                 "points": [{"x": i * 3 + 0.5, "y": 0.5}, {"x": i * 3 + 2.5, "y": 0.5}]}
                for i, (kind, entity_id) in enumerate(domains) if i > 0]
        person["data"]["content"].update(originalPlan=[
            {"kind": "Activity", "activityType": "home", "nodeId": origin,
             "endTime": {"kind": "AtTick", "tick": 1}}, leg,
            {"kind": "Activity", "activityType": "work", "nodeId": destination,
             "endTime": {"kind": "AtTick", "tick": 25}}], ownedVehicles={}, vehicleCurrentNode={})
    write(people_path, people)
    simulation = read_simulation(root / "simulation.json")
    simulation.update(endTick=30, duration=30, timeManagerType="discrete-event")
    simulation.setdefault("settings", {})["htc.routing.cache-strategy"] = "disabled"
    if signal:
        simulation["actorsDataSources"].append({"id": "signals", "classType": f"{namespace}.actor.TrafficSignal",
            "creationType": "LoadBalancedDistributed", "loadingStrategy": "EAGER", "entityLifecycle": "STATIC",
            "dataSource": {"sourceType": "json", "info": {"path": str(root / "data/traffic_signals_0.json")}}})
    if physical:
        transport = next(m for m in simulation["modelInstances"] if "mobility" in m["namespaces"])
        transport.setdefault("resources", {})["spatialTopology"] = "walkway"
        simulation.setdefault("globalDataSources", []).append({"id": "walkway", "loader": "spatial-topology",
            "sha256": hashlib.sha256(topology_path.read_bytes()).hexdigest(),
            "dataSource": {"sourceType": "json", "info": {"path": str(topology_path)}}})
    write_scenario(root / "simulation.json", simulation)
    return root / "simulation.json", {str(person["id"]) for person in people}


def validate(output, physical, expected, transfer=False, signal=False):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for path in (output / "reports").rglob("*.jsonl")
            for line in path.read_text().splitlines()]
    def events(label):
        return [row["data"] for row in rows if row.get("event_type") == label]
    completed = events("person_walking_completed")
    assert len(completed) == 2 and {str(d["person_id"]) for d in completed} == expected, completed
    assert all(d["distance"] == (8 if transfer else 4) for d in completed), completed
    assert not events("person_trip_aborted"), events("person_trip_aborted")
    progress = events("spatial_walk_progress")
    if physical:
        assert (len(progress) >= 12 if transfer else len(progress) == 8), progress
        assert sum(bool(d["completed"]) for d in progress) == 2, progress
        arrival_ticks = sorted(d["tick"] for d in completed)
        assert arrival_ticks[0] >= 6 and arrival_ticks[1] > arrival_ticks[0], arrival_ticks
        positions = {}
        for data in progress:
            cell = (int(data["x_m"]), int(data["y_m"]))
            occupied = positions.setdefault(data["tick"], set())
            assert cell not in occupied, (data, positions)
            occupied.add(cell)
        if transfer:
            for label in ("spatial_transfer_committed", "spatial_transfer_released"):
                handoffs = events(label)
                assert len(handoffs) == 4, (label, handoffs)
                assert {(str(d["person_id"]), d["source_section"]) for d in handoffs} == {
                    (person_id, section) for person_id in expected for section in (0, 1)}, handoffs
            for person_id in expected:
                path = sorted((d for d in progress if str(d["person_id"]) == person_id), key=lambda d: d["tick"])
                distances = [d["distance_m"] for d in path]
                assert distances == sorted(distances), path
                moving = [d for i, d in enumerate(path) if i == 0 or d["distance_m"] > path[i - 1]["distance_m"]]
                assert [d["section_index"] for d in moving] == [0, 0, 1, 1, 2, 2], path
                assert [d["distance_m"] for d in moving] == [1, 2, 4, 5, 7, 8], path
                assert len({d["tick"] for d in path}) == len(path), path
            if signal:
                node_entries = [d for d in events("spatial_transfer_reserved") if d["target_kind"] == "Node"]
                assert len(node_entries) == 2 and all(d["tick"] > 12 for d in node_entries), node_entries
                assert min(d["tick"] for d in completed) >= 22, completed
    else:
        assert not progress, progress
        assert all(d["tick"] == 4 for d in completed), completed
    return {"passed": True, "physical": physical, "transfer": transfer, "signal": signal,
            "committed_transfers": len(events("spatial_transfer_committed")),
            "released_transfers": len(events("spatial_transfer_released")),
            "arrivals": sorted(d["tick"] for d in completed),
            "completed_walks": len(completed), "progress_rows": len(progress), "distance_m": [d["distance"] for d in completed]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=54800)
    parser.add_argument("--modes", nargs="+", choices=("legacy", "physical", "transfer", "signal"),
                        default=["legacy", "physical", "transfer", "signal"])
    parser.add_argument("--namespaces", nargs="+", choices=("hybrid", "mobility"), default=["hybrid", "mobility"])
    args = parser.parse_args()
    jar = args.jar.resolve()
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    engine = Path(__file__).resolve().parents[1]
    scripts = engine.parent / "htc-scenarios/scripts/scenario"
    contracts = root / "contracts"
    env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    java(jar, "org.interscity.htc.core.util.scenario.ScenarioContractExport", contracts, env)
    java(jar, "org.interscity.htc.core.modelbinding.ModelCatalogExport", contracts / "models", env)
    os.environ["HTC_CONFIGURATION_SCHEMAS_DIR"] = str(contracts)
    config = root / "runtime.conf"
    config.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes = []
    for namespace in args.namespaces:
        for mode in args.modes:
            physical, transfer, signal = mode != "legacy", mode in ("transfer", "signal"), mode == "signal"
            name = f"{namespace}-{mode}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario, expected = prepare(root / name, namespace, physical, jar,
                                         scripts / "generate_hybrid_scenario.py", scoped, transfer=transfer, signal=signal)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
                "--simulation", str(scenario), "--output", str(output), "--nodes", "1",
                "--base-port", str(args.base_port + 100 * len(outcomes)), "--timeout", "60", "--extra-config", str(config)],
                check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, physical, expected, transfer=transfer, signal=signal), namespace=namespace))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
