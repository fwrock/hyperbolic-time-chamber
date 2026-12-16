#!/usr/bin/env python3
"""Bounded real-actor validation of planned and spontaneous physical participation."""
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
WORLD, PERSON = 900000001, 900000002


def prepare(root, namespace, planned, jar, generator, env, site_motion=False, spatial_vision=False, lemos=False):
    scenario, _ = walking["prepare"](root, namespace, False, jar, generator, env)
    links_path = root / "data/links_0.json"
    links = json.loads(links_path.read_text())
    first = links[0]
    origin, destination = (first["data"]["content"][key] for key in ("from", "to"))
    reverse = next(link for link in links if link["data"]["content"]["from"] == destination
                   and link["data"]["content"]["to"] == origin)
    domains = [("Node", origin, 0, 2), ("Link", first["id"], 2, 6), ("Node", destination, 6, 8)]
    topology = {"version": 1, "coordinateSystem": "local-metric:civil-participation",
        "grid": {"origin": {"x": 0, "y": 0}, "cellSizeMeters": 1}, "surfaces": [
            {"id": f"section-{i}", "owner": {"kind": kind, "id": entity_id}, "area": {"vertices": [
                {"x": left, "y": 0}, {"x": right, "y": 0}, {"x": right, "y": 3}, {"x": left, "y": 3}]}}
            for i, (kind, entity_id, left, right) in enumerate(domains)]}
    topology_path = root / "data/walking-topology.json"
    write(topology_path, topology)
    digest = next(line for line in java(jar, "org.interscity.htc.model.spatial.walking.SpatialTopologyResources",
                                      topology_path, env).splitlines() if re.fullmatch("[0-9a-f]{64}", line))
    reference = {"config": {"topologyId": "walkway", "topologySha256": digest}}
    first["data"]["content"].update(length=4, lanes=0, capacity=0, simulationMode="MESO", spatial=reference)
    write(links_path, links)
    nodes_path = root / "data/nodes_0.json"
    nodes = json.loads(nodes_path.read_text())
    for node in nodes:
        if node["id"] in (origin, destination):
            node["data"]["content"]["spatial"] = reference
    write(nodes_path, nodes)
    write(root / "data/persons_0.json", [])
    simulation = read_simulation(scenario)
    simulation.update(endTick=120, duration=120)
    transport = next(m for m in simulation["modelInstances"] if "mobility" in m["namespaces"])
    transport.setdefault("resources", {})["spatialTopology"] = "walkway"
    simulation.setdefault("globalDataSources", []).append({"id": "walkway", "loader": "spatial-topology",
        "sha256": hashlib.sha256(topology_path.read_bytes()).hexdigest(),
        "dataSource": {"sourceType": "json", "info": {"path": str(topology_path)}}})
    environment = {"legitimacy": 0.0, "arrestsEnabled": False,
                   "neighborhoods": {str(n): {"nodes": [n]} for n in (origin, destination)}}
    person = {"originalPlan": [
        {"kind": "Activity", "activityType": "home", "nodeId": origin, "endTime": {"kind": "AtTick", "tick": 90}},
        {"kind": "Activity", "activityType": "work", "nodeId": origin, "endTime": {"kind": "AtTick", "tick": 110}}],
        "civil": {"config": {"enabled": True, "behavior": "Epstein", "environment": {"id": WORLD},
            "plannedParticipation": planned, "participationTick": 0,
            "evaluationIntervalTicks": 3, "evaluationEndTick": 20,
            "destinationNodeId": destination, "participationDurationTicks": 4,
            "keepAliveAfterPlan": False, "epstein": {"hardship": 1.0, "riskAversion": 0.0},
            "spatialWalking": {"topology": reference["config"], "speedMetersPerSecond": 1.4,
                "linkAliases": [{"routeLinkId": reverse["id"], "physicalLinkId": first["id"]}]}}}}
    if site_motion:
        person["civil"]["config"]["participationDurationTicks"] = 12
        person["civil"]["config"]["spatialWalking"]["siteMotion"] = {
            "waypoints": [{"x": 7.5, "y": 2.5}, {"x": 6.5, "y": 2.5}], "intervalTicks": 1}
    if lemos:
        person["civil"]["config"].update(behavior="Lemos2015", lemos={"mode": "Global", "function": "WeightedAverage",
            "initialLegitimacy": 0.85, "individual": {"hardship": 1, "riskAversion": 0}})
    if spatial_vision:
        assert not site_motion, "vision fixture uses stationary police on the motion fixture's endpoint"
        vision = {"topology": reference["config"], "rangeMeters": 1.1}
        person["spatialVision"] = vision
        person["civil"]["config"]["evaluationEndTick"] = 25
        def local_leg(node, x, y):
            return {"kind": "WalkLeg", "originNodeId": node, "destinationNodeId": node, "precomputedRoute": [],
                "spatial": {"linkId": 0, "originDomain": {"kind": "Node", "id": node},
                    "points": [{"x": x, "y": y}], "speedMetersPerSecond": 1.4, "holdAtDestination": True}}
        person["originalPlan"].insert(0, local_leg(origin, 0.5, 2.5))
        police_path = root / "data/civil_spatial_police.json"
        officers = []
        for actor_id, x, y in ((PERSON + 1, 7.5, 2.5), (PERSON + 2, 6.5, 0.5)):
            officers.append({"id": actor_id, "typeActor": "civil.actor.Police", "creationType": "LoadBalancedDistributed",
                "data": {"dataType": f"model.{namespace}.entity.state.PersonState", "content": {
                    "originalPlan": [local_leg(destination, x, y), {"kind": "Activity", "activityType": "police_duty",
                        "nodeId": destination, "endTime": {"kind": "AtTick", "tick": 110}}],
                    "spatialVision": vision, "civilPolice": {"config": {"enabled": True,
                        "environment": {"id": WORLD}, "actionStartTick": 5, "actionEndTick": 30,
                        "actionIntervalTicks": 2, "arrestProbability": 0, "keepAliveAfterPlan": False}}}}})
        write(police_path, officers)
        simulation["actorsDataSources"].append({"id": "spatial-police", "classType": "civil.actor.Police",
            "creationType": "LoadBalancedDistributed", "loadingStrategy": "EAGER", "entityLifecycle": "STATIC",
            "dataSource": {"sourceType": "json", "info": {"path": str(police_path)}}})
    for filename, cls, dtype, actor_id, content in (
            ("civil_environment.json", "civil.actor.CivilEnvironment", "model.civil.entity.state.CivilEnvironmentState", WORLD, environment),
            ("civil_people.json", "civil.actor.Civilian", f"model.{namespace}.entity.state.PersonState", PERSON, person)):
        path = root / "data" / filename
        write(path, [{"id": actor_id, "typeActor": cls, "creationType": "LoadBalancedDistributed",
                      "data": {"dataType": dtype, "content": content}}])
        simulation["actorsDataSources"].append({"id": path.stem, "classType": cls,
            "creationType": "LoadBalancedDistributed", "loadingStrategy": "EAGER", "entityLifecycle": "STATIC",
            "dataSource": {"sourceType": "json", "info": {"path": str(path)}}})
    write_scenario(scenario, simulation)
    return scenario, origin, destination


def validate(output, planned, origin, destination, site_motion=False, spatial_vision=False, lemos=False):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for path in (output / "reports").rglob("*.jsonl") for line in path.read_text().splitlines()]
    def events(label):
        return [row["data"] for row in rows if row.get("event_type") == label and
                ("person_id" not in row["data"] or str(row["data"]["person_id"]) == str(PERSON))]
    transitions = sorted(events("civil_transition"), key=lambda d: d["tick"])
    assert [d["phase"] for d in transitions] == ["Outbound", "Present", "Returning", "Completed"], transitions
    walks = sorted(events("person_walking_completed"), key=lambda d: d["tick"])
    if spatial_vision:
        assert len(walks) == 3 and walks[0]["distance"] == 0, walks
        walks = walks[1:]
    assert len(walks) == 2 and all(abs(d["distance"] - 6) < 1e-8 for d in walks), walks
    assert transitions[1]["tick"] == walks[0]["tick"] and transitions[1]["node_id"] == destination, (transitions, walks)
    duration = 12 if site_motion else 4
    assert transitions[2]["tick"] == transitions[1]["tick"] + duration, transitions
    assert transitions[3]["tick"] == walks[1]["tick"] and transitions[3]["node_id"] == origin, (transitions, walks)
    decisions = events("civil_lemos_decision" if lemos else "civil_epstein_decision")
    early = [d for d in decisions if d["tick"] <= transitions[0]["tick"]]
    assert bool(early) != planned, (planned, early)
    assert len(events("spatial_transfer_committed")) == len(events("spatial_transfer_released")) == 4
    assert not events("person_trip_aborted") and not events("civil_return_unavailable")
    activities = sorted(events("person_activity_start"), key=lambda d: d["tick"])
    assert [d["activity_type"] for d in activities] == ["home", "civil_participation", "civil_return", "home", "work"], activities
    completed = events("person_schedule_complete")
    assert len(completed) == 1 and completed[0]["tick"] == 110 and completed[0]["total_distance"] == (14 if site_motion else 12), completed
    moves = events("civil_site_move_result")
    if site_motion:
        assert len(moves) == 2 and all(d["reached"] and d["status"] == "Holding" for d in moves), moves
        assert all(transitions[1]["tick"] < d["tick"] < transitions[2]["tick"] for d in moves), moves
        assert sum(d["distance_m"] for d in moves) == 2, moves
        physical_moves = events("spatial_hold_moved")
        assert len(physical_moves) == 2 and all(d["domain_kind"] == "Node" and int(d["domain_id"]) == destination for d in physical_moves), physical_moves
    else:
        assert not moves, moves
    if spatial_vision:
        observations = [row["data"] for row in rows if row.get("event_type") == "person_spatial_observation"]
        assert any(str(d["person_id"]) == str(PERSON) and d["status"] == "Complete" for d in observations), observations
        assert any(str(d["person_id"]) == str(PERSON + 1) and d["status"] == "Complete" and d["visible_count"] == 1 for d in observations), observations
        on_site = [d for d in decisions if transitions[1]["tick"] < d["tick"] < transitions[2]["tick"]]
        assert on_site and all(d["police"] == 1 for d in on_site), on_site
    return {"passed": True, "planned": planned, "site_motion": site_motion, "spatial_vision": spatial_vision,
            "behavior": "Lemos2015" if lemos else "Epstein",
            "site_move_distance_m": sum(d["distance_m"] for d in moves),
            "transitions": transitions, "distance_m": [d["distance"] for d in walks],
            "committed_transfers": 4, "released_transfers": 4, "routine_completed_tick": completed[0]["tick"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=26500)
    parser.add_argument("--site-motion", action="store_true", help="exercise local movement without restarting the activity")
    parser.add_argument("--spatial-vision", action="store_true", help="exercise inherited civil/police spatial perception")
    parser.add_argument("--lemos", action="store_true", help="use Lemos2015 instead of Epstein")
    args = parser.parse_args()
    jar, root = args.jar.resolve(), args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    scripts = Path(__file__).resolve().parents[2] / "htc-scenarios/scripts/scenario"
    contracts = root / "contracts"
    env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    java(jar, "org.interscity.htc.core.util.scenario.ScenarioContractExport", contracts, env)
    java(jar, "org.interscity.htc.core.modelbinding.ModelCatalogExport", contracts / "models", env)
    os.environ["HTC_CONFIGURATION_SCHEMAS_DIR"] = str(contracts)
    extra = root / "runtime.conf"
    extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes = []
    for namespace in ("hybrid", "mobility"):
        for planned in (True, False):
            name = f"{namespace}-{'planned' if planned else 'adhesion'}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario, origin, destination = prepare(root / name, namespace, planned, jar,
                scripts / "generate_hybrid_scenario.py", scoped, site_motion=args.site_motion,
                spatial_vision=args.spatial_vision, lemos=args.lemos)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
                "--simulation", str(scenario), "--output", str(output), "--nodes", "1", "--base-port",
                str(args.base_port + len(outcomes) * 100), "--timeout", "60", "--extra-config", str(extra)],
                check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, planned, origin, destination, site_motion=args.site_motion,
                                          spatial_vision=args.spatial_vision, lemos=args.lemos), namespace=namespace))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
