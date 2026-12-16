#!/usr/bin/env python3
"""Validate HAR coordination and physical police orders under the real TM."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

walking = runpy.run_path(str(Path(__file__).with_name("validate-spatial-walking.py")))
write, java = walking["write"], walking["java"]
read_simulation, write_scenario = walking["read_simulation"], walking["write_scenario"]
WORLD, TARGET = 900001, 900002
OFFICER_POSITIONS = [{"x": x, "y": y} for x, y in ((0.625, 0.875), (0.875, 0.625), (1.125, 0.875),
                                                       (1.375, 0.875), (1.375, 1.125), (1.625, 0.875))]
MISSION_STATIONARY_POSITIONS = [{"x": x, "y": y} for x, y in ((0.625, 0.875), (0.875, 0.625),
    (1.125, 0.875), (0.625, 0.625), (1.125, 0.625), (0.625, 1.125))]
TARGET_POSITION = {"x": 0.875, "y": 0.875}


def prepare(root, namespace, mode, jar, generator, env):
    scenario, _ = walking["prepare"](root, namespace, False, jar, generator, env)
    links = json.loads((root / "data/links_0.json").read_text())
    node_id = links[0]["data"]["content"]["from"]
    topology = {"version": 1, "coordinateSystem": "local-metric:har-team-fixture",
        "grid": {"origin": {"x": 0, "y": 0}, "cellSizeMeters": 0.25}, "surfaces": [{"id": "site",
            "owner": {"kind": "Node", "id": node_id}, "area": {"vertices": [
                {"x": 0, "y": 0}, {"x": 4, "y": 0}, {"x": 4, "y": 4}, {"x": 0, "y": 4}]}}]}
    if mode in ("native-hidden", "runtime-hidden"):
        def surface(name, low, high):
            return {"id": name, "owner": {"kind": "Node", "id": node_id}, "area": {"vertices": [
                {"x": 0, "y": low}, {"x": 4, "y": low}, {"x": 4, "y": high}, {"x": 0, "y": high}]}}
        topology["surfaces"] = [surface("below-wall", 0, 1), surface("above-wall", 1.5, 4)]
    topo_path = root / "data/har-topology.json"
    write(topo_path, topology)
    digest = next(line for line in java(jar, "org.interscity.htc.model.spatial.walking.SpatialTopologyResources",
        topo_path, env).splitlines() if re.fullmatch("[0-9a-f]{64}", line))
    spatial = {"topologyId": "har-site", "topologySha256": digest}
    nodes_path = root / "data/nodes_0.json"
    nodes = json.loads(nodes_path.read_text())
    next(n for n in nodes if n["id"] == node_id)["data"]["content"]["spatial"] = {"config": spatial}
    write(nodes_path, nodes)
    write(root / "data/persons_0.json", [])
    simulation = read_simulation(scenario)
    simulation.update(endTick=30, duration=30, dynamicActorTypes=["civil.actor.ArrestTeam"])
    transport = next(m for m in simulation["modelInstances"] if "mobility" in m["namespaces"])
    transport.setdefault("resources", {})["spatialTopology"] = "har-site"
    simulation.setdefault("globalDataSources", []).append({"id": "har-site", "loader": "spatial-topology",
        "sha256": hashlib.sha256(topo_path.read_bytes()).hexdigest(),
        "dataSource": {"sourceType": "json", "info": {"path": str(topo_path)}}})
    def source(name, cls, dtype, rows):
        path = root / "data" / name
        write(path, [{"id": actor_id, "typeActor": cls, "creationType": "LoadBalancedDistributed",
            "data": {"dataType": dtype, "content": content}} for actor_id, content in rows])
        simulation["actorsDataSources"].append({"id": path.stem, "classType": cls,
            "creationType": "LoadBalancedDistributed", "loadingStrategy": "EAGER", "entityLifecycle": "STATIC",
            "dataSource": {"sourceType": "json", "info": {"path": str(path)}}})
    def body(position):
        return {"originalPlan": [{"kind": "WalkLeg", "originNodeId": node_id, "destinationNodeId": node_id,
            "precomputedRoute": [], "spatial": {"linkId": 0, "originDomain": {"kind": "Node", "id": node_id},
                "points": [position], "speedMetersPerSecond": 1, "holdAtDestination": True}},
            {"kind": "Activity", "activityType": "fixture", "nodeId": node_id,
             "endTime": {"kind": "AtTick", "tick": 25}}]}
    mission = mode.startswith("mission-")
    runtime = mode.startswith("runtime-") or mission
    native = mode.startswith("native-") or runtime
    confirming = mode.startswith("capture-") or native
    physical = mode.startswith("physical-") or confirming
    positions = ([{"x": x, "y": y} for x, y in ((0.375, 1.875), (0.875, 1.875), (1.375, 1.875),
        (2.875, 2.875), (3.125, 2.875), (3.375, 2.875))] if mode == "physical-approach" or mode.startswith(("capture-", "native-", "runtime-", "mission-")) else OFFICER_POSITIONS)
    if mode == "mission-stationary":
        positions = MISSION_STATIONARY_POSITIONS
    def officer(i, position):
        content = body(position)
        if physical:
            content["civilPolice"] = {"config": {"har": {"team": {"id": 1000 + i // 3,
                "classType": "civil.actor.PoliceTeam"}, "speedMetersPerSecond": 1, "nativePerception": native}}}
            if native:
                content["spatialVision"] = {"topology": spatial, "rangeMeters": 7}
        return content
    source("har_officers.json", "civil.actor.Police", f"model.{namespace}.entity.state.PersonState",
           [(201 + i, officer(i, p)) for i, p in enumerate(positions)])
    target_position = TARGET_POSITION
    actual_position = {"x": 2.125, "y": 0.875} if mode == "capture-moved" else target_position
    target_body = body(actual_position)
    if confirming:
        target_body["civil"] = {"config": {"harCapture": {"registry": {"id": WORLD}}},
            "harState": {"config": {}, "traits": {"grievance": 0.5, "riskAversion": 0.5, "neuroticism": 0.5},
                         "mode": "Peaceful" if mode in ("capture-peaceful", "native-peaceful") else "Violent", "energy": 300}}
        if native:
            target_body["civil"]["config"]["harPerception"] = {"resistance": 2}
            if mode in ("native-unavailable", "runtime-budget"):
                target_body["civil"].pop("harState", None)
    if runtime:
        profile = {"arrestScale": 2.3, "riskFormula": "Continuous", "startTick": 4, "endTick": 20,
            "individual": {"grievance": 0.1 if mode in ("runtime-inhibited", "runtime-pair") else 1,
                "riskAversion": 1 if mode in ("runtime-inhibited", "runtime-pair") else 0,
                "neuroticism": 0.5, "violenceThreshold": 0.2, "maxPoliceContacts": 1 if mode == "runtime-budget" else 256},
            "initialMode": "Retreat" if mode == "runtime-hidden" else "Peaceful", "captureTeamPerception": mission}
        target_body["civil"]["config"]["harRuntime"] = profile
        target_body["civil"].pop("harState", None)
        target_body["spatialVision"] = {"topology": spatial, "rangeMeters": 7}
        if mission:
            target_body["civil"]["config"]["harCapture"]["trackModeChanges"] = True
            if mode in ("mission-cancel", "mission-stationary"):
                target_body["civil"]["config"]["harPerception"]["resistance"] = 1000
        if mode in ("runtime-pair", "mission-bystander", "mission-stationary"):
            partner = body({"x": 0.875, "y": 1.125})
            partner["originalPlan"][-1]["endTime"]["tick"] = 12 if mode == "runtime-pair" else 25
            partner["civil"] = {"config": dict(target_body["civil"]["config"])}
            if mission:
                partner["civil"]["config"]["harRuntime"] = dict(profile, individual=dict(profile["individual"], grievance=0.1, riskAversion=1))
            partner["spatialVision"] = target_body["spatialVision"]
            source("har_partner.json", "civil.actor.Civilian", f"model.{namespace}.entity.state.PersonState", [(900004, partner)])
    source("har_target.json", "civil.actor.Civilian", f"model.{namespace}.entity.state.PersonState", [(TARGET, target_body)])
    if mode in ("capture-confirmed", "capture-window", "native-capture", "runtime-activate", "mission-target", "mission-bystander"):
        sentinel = body(target_position)
        sentinel["startTick"] = 13
        source("har_sentinel.json", f"{namespace}.actor.Person", f"model.{namespace}.entity.state.PersonState", [(900003, sentinel)])
    source("har_registry.json", "civil.actor.CivilEnvironment", "model.civil.entity.state.CivilEnvironmentState", [(WORLD, {})])
    target = {"target": {"id": TARGET, "classType": f"civil.coupling.mobility.{namespace}.Civilian"},
        "position": target_position, "mode": "Peaceful" if mode == "peaceful" else "Violent", "resistance": 10 if mode == "expired" else 2}
    teams = []
    for index in range(2):
        ids = range(0, 3) if index == 0 or mode == "duplicate-roster" else range(3, 6)
        roster = [{"officer": {"id": 201 + i, "classType": f"civil.coupling.mobility.{namespace}.Police"},
                   "formation": positions[i]} for i in ids]
        observations = [{"officer": m["officer"], "fromTick": 4, "untilTick": 6 if mode == "expired" else 20,
                         "position": m["formation"], "targets": [] if confirming and index == 1 else [target]} for m in roster]
        teams.append((1000 + index, {"startTick": 5, "endTick": 11 if mode == "capture-window" else 10 if mode == "mission-cancel" else 20, "registry": {"id": WORLD}, "members": roster,
            "captureActorIdBase": 10000 + index * 10000, "observations": [] if native else observations, "nativePerception": native,
            "physicalOrders": physical, "confirmCaptures": confirming, "trackModeChanges": mission, "maxCaptureActors": 1 if confirming else 10000, "captureRangeMeters": 0.1 if mode == "physical-blocked" else 0.5}))
    source("har_teams.json", "civil.actor.PoliceTeam", "model.civil.entity.state.PoliceTeamState", teams)
    write_scenario(scenario, simulation)
    return scenario


def validate(output, mode):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for p in (output / "reports").rglob("*.jsonl") for line in p.read_text().splitlines()]
    def events(label): return [r["data"] for r in rows if r.get("event_type") == label]
    registered, dispatched = events("har_team_registered"), events("har_team_dispatched")
    assert len(registered) == 2, registered
    assert sum(d["status"] == "Granted" for d in registered) == (1 if mode == "duplicate-roster" else 2), registered
    proposals = events("har_capture_proposed")
    progress = events("har_capture_progress")
    if mode in ("peaceful", "native-peaceful", "native-hidden", "native-unavailable", "runtime-inhibited", "runtime-hidden", "runtime-budget", "runtime-pair"):
        assert not dispatched and not progress and not proposals, (dispatched, progress, proposals)
    else:
        assert len(dispatched) == 1 and len(events("har_target_released")) == 1, dispatched
        assert len(events("har_capture_closed")) == 1, events("har_capture_closed")
        assert bool(proposals) != (mode in ("expired", "physical-blocked", "mission-cancel", "mission-stationary")), proposals
        ticks = [d["as_of_tick"] for d in progress]
        assert len(ticks) == len(set(ticks)), progress
        assert all(len(d["active_members"]) == 3 for d in progress), progress
        if mode == "expired": assert len(progress) == 1 and progress[0]["progress"] <= 3, progress
    completed = events("person_schedule_complete")
    assert len(completed) == (8 if mode in ("runtime-pair", "mission-bystander", "mission-stationary") else 7) and all(d["tick"] == (12 if mode == "runtime-pair" and str(d["person_id"]) == "900004" else 25) for d in completed), completed
    motion = events("har_police_motion_result")
    if mode.startswith(("physical-", "capture-", "native-", "runtime-", "mission-")):
        assert motion and all(d["tick"] <= 20 for d in motion), motion
        assert all(d["status"] in ("Holding", "Occupied") for d in motion), motion
        assert all(d["order_tick"] < d["tick"] for d in motion), motion
        keys = [(str(d["police_id"]), d["tick"]) for d in motion]
        assert len(keys) == len(set(keys)), motion
        samples = {(str(d["police_id"]), d["tick"]): d for d in motion}
        prior = 0
        capture_range = 0.1 if mode == "physical-blocked" else 0.5
        for cycle in sorted(progress, key=lambda d: d["as_of_tick"]):
            contacts = 0
            for officer_id in cycle["active_members"]:
                sample = samples[(str(officer_id), cycle["as_of_tick"])]
                contacts += ((sample["x_m"] - TARGET_POSITION["x"]) ** 2 +
                             (sample["y_m"] - TARGET_POSITION["y"]) ** 2) ** 0.5 <= capture_range
            assert abs(cycle["progress"] - prior - contacts) < 1e-8, (cycle, contacts, prior)
            prior = cycle["progress"]
        if mode == "physical-approach" or mode.startswith("capture-") or mode in ("native-capture", "runtime-activate", "mission-target", "mission-bystander"):
            assert any(d["distance_m"] > 0 for d in motion) and any(d["total_distance"] > 0 for d in completed), motion
            assert all(d["as_of_tick"] >= 6 for d in progress), progress
        elif mode == "mission-cancel":
            assert any(d["distance_m"] > 0 for d in motion), motion
        elif mode.startswith(("native-", "runtime-", "mission-")):
            assert all(d["distance_m"] == 0 for d in motion), motion
        else:
            assert any(d["status"] == "Occupied" for d in motion), motion
            assert all(d["distance_m"] == 0 for d in motion), motion
            assert all(d["progress"] == 0 for d in progress), progress
        distances = {str(d["person_id"]): d["total_distance"] for d in completed}
        for officer_id in range(201, 207):
            travelled = sum(d["distance_m"] for d in motion if str(d["police_id"]) == str(officer_id))
            assert abs(distances[str(officer_id)] - travelled) < 1e-8, (officer_id, distances, motion)
    else:
        assert not motion and all(d["total_distance"] == 0 for d in completed), completed
    placed = [d for d in events("spatial_walk_progress") if d["completed"]]
    positions = ([{"x": x, "y": y} for x, y in ((0.375, 1.875), (0.875, 1.875), (1.375, 1.875),
        (2.875, 2.875), (3.125, 2.875), (3.375, 2.875))] if mode == "physical-approach" or mode.startswith(("capture-", "native-", "runtime-", "mission-")) else OFFICER_POSITIONS)
    if mode == "mission-stationary":
        positions = MISSION_STATIONARY_POSITIONS
    expected = {str(201 + i): (p["x"], p["y"]) for i, p in enumerate(positions)}
    expected[str(TARGET)] = (2.125, 0.875) if mode == "capture-moved" else (TARGET_POSITION["x"], TARGET_POSITION["y"])
    accepted = mode in ("capture-confirmed", "capture-window", "native-capture", "runtime-activate", "mission-target", "mission-bystander")
    confirmations, captured, rejected = events("har_capture_confirmed"), events("har_civil_captured"), events("har_capture_rejected")
    if accepted:
        assert len(confirmations) == len(captured) == 1 and not rejected, (confirmations, captured, rejected)
        assert confirmations[0]["tick"] > proposals[0]["tick"] and captured[0]["tick"] == confirmations[0]["tick"], (proposals, confirmations, captured)
        if mode == "capture-window":
            assert confirmations[0]["tick"] == captured[0]["tick"] == 11, (confirmations, captured)
        assert all(str(d["person_id"]) != str(TARGET) for d in completed), completed
        expected["900003"] = (TARGET_POSITION["x"], TARGET_POSITION["y"])
        sentinel = [d for d in placed if str(d["person_id"]) == "900003"]
        assert len(sentinel) == 1 and captured[0]["tick"] < sentinel[0]["tick"] < 25, sentinel
    elif mode.startswith("capture-"):
        assert not confirmations and not captured and rejected, (confirmations, captured, rejected)
        reason = "NotViolent" if mode == "capture-peaceful" else "PositionChanged"
        assert all(d["result"] == reason for d in rejected), rejected
    else:
        assert not confirmations and not captured and not rejected

    if mode.startswith(("native-", "runtime-", "mission-")):
        initial = json.loads((output.parent / output.name.removeprefix("run-") / "data/har_teams.json").read_text())
        assert all(not row["data"]["content"]["observations"] for row in initial), initial
        native_frames = events("har_native_officer_observation")
        rounds = events("har_native_team_observation")
        assert native_frames and rounds, (native_frames, rounds)
        assert all(d["as_of_tick"] == d["tick"] - 1 for d in native_frames + rounds), (native_frames, rounds)
        if mode in ("native-unavailable", "runtime-budget"):
            assert all(d["status"] == "Unavailable" for d in native_frames), native_frames
        elif mode in ("native-hidden", "runtime-hidden"):
            assert all(d["status"] == "Complete" and not d["targets"] for d in native_frames), native_frames
        elif mode == "native-peaceful":
            assert any(TARGET in d["targets"] for d in native_frames), native_frames
        else:
            assert any(TARGET in d["targets"] for d in native_frames), native_frames

    steps, suspended = events("har_runtime_step"), events("har_runtime_suspended")
    if mode.startswith(("runtime-", "mission-")):
        initial_target = json.loads((output.parent / output.name.removeprefix("run-") / "data/har_target.json").read_text())[0]["data"]["content"]["civil"]
        assert "harState" not in initial_target, initial_target
        if mode == "runtime-budget":
            assert not steps and len(suspended) == 1 and suspended[0]["reason"] == "BudgetExceeded", (steps, suspended)
        else:
            assert steps and not suspended, (steps, suspended)
            ids = {str(TARGET), "900004"} if mode in ("runtime-pair", "mission-bystander", "mission-stationary") else {str(TARGET)}
            assert {str(d["person_id"]) for d in steps} == ids, steps
            for actor_id in ids:
                own = sorted((d for d in steps if str(d["person_id"]) == actor_id), key=lambda d: d["tick"])
                ticks = [d["tick"] for d in own]
                assert ticks == list(range(4, ticks[-1] + 1)), own
                if mode not in ("runtime-activate", "mission-target", "mission-bystander"):
                    assert ticks[-1] == (12 if mode == "runtime-pair" and actor_id == "900004" else 19), own
                elif actor_id == str(TARGET):
                    assert ticks[-1] < captured[0]["tick"], (own, captured)
                else:
                    assert ticks[-1] == 19, own
                assert all(d["as_of_tick"] == d["tick"] - 1 and d["energy"] == 300 and d["completed_action"] == "None" for d in own), own
                if mode == "runtime-hidden":
                    assert own[0]["previous_mode"] == "Retreat" and own[0]["mode"] == "Peaceful" and own[1]["mode"] == "Violent", own
                    assert all(d["police"] == 0 and d["arrest_probability"] == 0 for d in own), own
                elif mode in ("runtime-inhibited", "runtime-pair"):
                    assert all(d["mode"] == "Peaceful" and d["arrest_probability"] > 0.99 for d in own), own
                elif mode.startswith("mission-") and actor_id == "900004":
                    assert own[0]["mode"] == "Peaceful", own
                else:
                    assert own[0]["previous_mode"] == "Peaceful" and own[0]["mode"] == "Violent", own
                    assert any(d["police_liking"] < 0 for d in own), own
        if mode in ("runtime-pair", "mission-bystander", "mission-stationary"):
            expected["900004"] = (0.875, 1.125)
    else:
        assert not steps and not suspended, (steps, suspended)

    if mode.startswith("mission-"):
        changes = events("har_police_mission_changed")
        assert changes and any(d["worker_id"] >= 0 for d in changes), changes
        positions_by_tick = {(str(d["police_id"]), d["tick"]): (d["x_m"], d["y_m"]) for d in motion}
        people = {str(TARGET): (TARGET_POSITION["x"], TARGET_POSITION["y"]), "900004": (0.875, 1.125)}
        for step in steps:
            at, person_id = step["as_of_tick"], str(step["person_id"])
            active = []
            for officer_id in range(201, 207):
                history = [d for d in changes if str(d["police_id"]) == str(officer_id) and d["from_tick"] <= at]
                current = max(history, key=lambda d: d["from_tick"]) if history else None
                if current and current["worker_id"] >= 0:
                    active.append((str(officer_id), current))
            direct = any(str(d["target_id"]) == person_id for _, d in active)
            approaching = False
            origin = people[person_id]
            for officer_id, assignment in active:
                if str(assignment["target_id"]) == person_id:
                    continue
                now, previous = positions_by_tick[(officer_id, at)], positions_by_tick[(officer_id, at - 1)]
                distance = lambda point: math.hypot(point[0] - origin[0], point[1] - origin[1])
                approaching |= distance(now) < distance(previous)
            assert ("BeingArrested" in step["events"]) == direct, (step, active)
            assert ("FeelingArrested" in step["events"]) == approaching, (step, active)
            assert step["events"].count("BeingArrested") <= 1 and step["events"].count("FeelingArrested") <= 1, step
        direct_steps = [d for d in steps if str(d["person_id"]) == str(TARGET) and "BeingArrested" in d["events"]]
        assert direct_steps and any(d["previous_mode"] == "Violent" and d["mode"] == "Retreat" for d in direct_steps), direct_steps
        if mode == "mission-bystander":
            indirect = [d for d in steps if str(d["person_id"]) == "900004" and "FeelingArrested" in d["events"]]
            assert indirect and any(d["mode"] == "Retreat" for d in indirect), indirect
        if mode == "mission-stationary":
            assert all(d["distance_m"] == 0 for d in motion), motion
            assert not any("FeelingArrested" in d["events"] for d in steps), steps
            assert all(d["mode"] == "Peaceful" for d in steps if str(d["person_id"]) == "900004"), steps
        close_tick = events("har_capture_closed")[0]["tick"]
        assert not any("BeingArrested" in d["events"] or "FeelingArrested" in d["events"] for d in steps if d["as_of_tick"] >= close_tick), (steps, close_tick)
        assigned = {str(d["police_id"]) for d in changes if d["worker_id"] >= 0}
        cleared = {str(d["police_id"]) for d in changes if d["worker_id"] == -1}
        assert assigned and assigned <= cleared, changes

    assert len(placed) == (7 + int(accepted) + int(mode in ("runtime-pair", "mission-bystander", "mission-stationary"))) and {str(d["person_id"]): (d["x_m"], d["y_m"]) for d in placed} == expected, placed
    assert not events("civil_detained") and not events("person_trip_aborted")
    return {"passed": True, "mode": mode, "registered_teams": sum(d["status"] == "Granted" for d in registered),
            "dynamic_capture_teams": len(dispatched), "capture_proposals": len(proposals), "progress_cycles": len(progress),
            "physical_people_completed": len(completed), "physical_positions_checked": len(placed),
            "physical_motion_cycles": len(motion), "confirmed_captures": len(confirmations),
            "rejected_captures": len(rejected), "freed_cell_reoccupied": accepted,
            "har_runtime_cycles": len(steps), "har_runtime_suspensions": len(suspended),
            "native_officer_frames": len(events("har_native_officer_observation")),
            "native_team_rounds": len(events("har_native_team_observation")),
            "observation_source": ("native HAR core cycles, physical visibility and civilian signals; sampled/configured traits" if mode.startswith(("runtime-", "mission-")) else
                                   "native physical visibility and live civilian signals; initial HAR state declared" if mode.startswith("native-") else
                                   "native confirmed officer positions; declared stationary target state" if mode.startswith(("physical-", "capture-"))
                                   else "declared stationary fixture; native producer pending")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--modes", nargs="+", default=["competing", "duplicate-roster", "expired", "peaceful",
        "physical-approach", "physical-blocked", "capture-confirmed", "capture-window", "capture-peaceful", "capture-moved", "native-capture", "native-peaceful", "native-hidden", "native-unavailable", "runtime-activate", "runtime-inhibited", "runtime-hidden", "runtime-budget", "runtime-pair", "mission-target", "mission-bystander", "mission-cancel", "mission-stationary"])
    parser.add_argument("--base-port", type=int, default=20000)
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
        for mode in args.modes:
            name = f"{namespace}-{mode}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, jar, scripts / "generate_hybrid_scenario.py", scoped)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar), "--simulation", str(scenario),
                "--output", str(output), "--nodes", "1", "--base-port", str(args.base_port + len(outcomes) * 100),
                "--timeout", "60", "--extra-config", str(extra)], check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, mode), namespace=namespace, scenario=name))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__": main()
