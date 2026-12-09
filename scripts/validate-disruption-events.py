#!/usr/bin/env python3
"""Run bounded car-only disruption scenarios against a built engine jar.

Requires the sibling htc-scenarios checkout. Uses one JVM per run and the real
conservative runtime; validates model outcomes as well as engine completion.
"""

import sys as _contract_sys
from pathlib import Path as _ContractPath
_contract_sys.path.insert(0, str(_ContractPath(__file__).resolve().parent))
from scenario_contracts import is_simulation, read_simulation, write_scenario

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

MODES = ("baseline", "closure", "slowdown", "blocked", "return", "skip", "no-route",
         "offer-enter", "offer-reroute", "offer-wait", "offer-unknown", "offer-cooldown", "offer-changed", "offer-plan-once", "offer-horizon", "terminal-walk", "no-route-horizon")


def read(path):
    value = json.loads(path.read_text())
    return read_simulation(path) if is_simulation(value) else value


def write(path, value):
    if is_simulation(value):
        return write_scenario(path, value)
    path.write_text(json.dumps(value, indent=2) + "\n")


def reports(root):
    return [json.loads(line) for path in (root / "reports").rglob("*.jsonl")
            for line in path.read_text().splitlines()]


def prepare(generator, root, namespace, mode, first_link=None):
    subprocess.run([sys.executable, str(generator), "--output-dir", str(root),
                    "--rows", "2", "--cols", "2", "--num-persons", "1", "--num-cars", "1",
                    "--num-bicycles", "0", "--num-motorcycles", "0", "--num-bus-lines", "0",
                    "--num-subway-lines", "0", "--micro-count", "0", "--num-activities", "2",
                    "--model", namespace], check=True, stdout=subprocess.DEVNULL)
    path = root / "data/persons_0.json"
    people = read(path)
    person = people[0]["data"]["content"]
    vehicle = person["ownedVehicles"]["car"]
    leg = {"kind": "PrivateVehicleLeg", "mode": "Car", "vehicle": vehicle}
    person["originalPlan"] = [
        {"kind": "Activity", "activityType": "home", "nodeId": 1,
         "endTime": {"kind": "AtTick", "tick": 10}},
        leg,
        {"kind": "Activity", "activityType": "shopping", "nodeId": 4,
         "endTime": {"kind": "AtTick", "tick": 200}},
    ]
    if mode in ("skip", "offer-plan-once"):
        person["originalPlan"] += [leg, {"kind": "Activity", "activityType": "work", "nodeId": 2,
                                          "endTime": {"kind": "AtTick", "tick": 200}}]
    response = {"return": "ReturnToOrigin", "skip": "SkipActivity"}.get(mode, "Reroute")
    person["disruptionPolicy"] = {"response": response, "reconsiderAfterTicks": 10}
    if mode.startswith("offer-"):
        person["disruptionPolicy"].update(acceptableDelayTicks=0, maximumWaitTicks=0, minimumRerouteBenefitTicks=1)
    if mode == "offer-enter":
        person["disruptionPolicy"]["acceptableDelayTicks"] = 30
    if mode == "offer-wait":
        person["disruptionPolicy"]["maximumWaitTicks"] = 30
    if mode == "offer-unknown":
        person["disruptionPolicy"].update(maximumWaitTicks=10, reconsiderAfterTicks=5)
    if mode == "offer-cooldown":
        person["disruptionPolicy"]["rerouteCooldownTicks"] = 100
    if mode == "offer-changed":
        person["disruptionPolicy"].update(response="Continue", reconsiderAfterTicks=5)
    if mode == "offer-plan-once":
        person["disruptionPolicy"].update(response="SkipActivity", acceptableDelayTicks=30)
    if mode == "no-route-horizon":
        person["disruptionPolicy"]["reconsiderAfterTicks"] = 300
    if mode == "offer-horizon":
        person["disruptionPolicy"].update(response="Wait", maximumWaitTicks=1000, reconsiderAfterTicks=300)
    if mode == "terminal-walk":
        person["originalPlan"] = [person["originalPlan"][0],
            {"kind": "WalkLeg", "originNodeId": 1, "destinationNodeId": 4},
            {"kind": "Activity", "activityType": "work", "nodeId": 4,
             "endTime": {"kind": "AtTick", "tick": 1000}}]
    write(path, people)
    path = root / "data/links_0.json"
    links = read(path)
    for link in links:
        state = link["data"]["content"]
        event = None
        if mode in ("slowdown", "return", "skip", "blocked") and state["from"] == 1:
            event = {"id": "flood", "cause": "Flood", "beginTick": 15, "endTick": 35,
                     "speedFactor": 0.5 if mode != "blocked" else 1.0,
                     "blockPassage": mode == "blocked"}
        if (mode == "closure" and link["id"] == first_link) or (mode in ("no-route", "no-route-horizon") and state["from"] == 1):
            event = {"id": "block", "cause": "Roadblock", "beginTick": 0, "endTick": 1000 if mode == "no-route-horizon" else 45, "closeEntry": True}
        if event:
            state["disruptions"] = [event]
        if mode.startswith("offer-") and (link["id"] == first_link or (mode == "offer-cooldown" and state["from"] == 1)):
            state["disruptions"] = [{"id": "offered-flood", "cause": "Flood", "beginTick": 0,
                                    "endTick": 20 if mode == "offer-wait" else 100,
                                    "speedFactor": 0.1 if mode in ("offer-reroute", "offer-wait", "offer-cooldown") else 0.5,
                                    "announceClearance": mode == "offer-wait"}]
            if mode == "offer-changed":
                state["disruptions"].append({"id": "new-block", "beginTick": 12, "endTick": 25, "closeEntry": True})
    if mode.startswith("offer-"):
        preferred_node = next(link["data"]["content"]["to"] for link in links if link["id"] == first_link)
        if mode == "offer-plan-once":
            person["originalPlan"][-1]["nodeId"] = preferred_node
            write(root / "data/persons_0.json", people)
        other_node = 3 if preferred_node == 2 else 2
        longer = set()
        if mode == "offer-wait":
            for link in links:
                state = link["data"]["content"]
                if (state["from"], state["to"]) in ((1, other_node), (other_node, 4)):
                    state["length"] = 1000
                    longer.add(link["id"])
        city_path = root / "data/city_map.json"
        city = read(city_path)
        for edge in city["edges"]:
            if edge["label"]["id"] == first_link:
                edge["weight"] = 1  # force an initial route through the offered road, regardless of ties
            if edge["label"]["id"] in longer:
                edge["label"]["length"] = edge["weight"] = 1000
        if mode == "offer-unknown":
            city["edges"] = [edge for edge in city["edges"]
                             if edge["source_id"] != 1 or edge["label"]["id"] == first_link]
        write(city_path, city)
    write(path, links)
    path = root / "simulation.json"
    simulation = read(path)
    duration = 500 if mode == "terminal-walk" else 240
    simulation.update(endTick=duration, duration=duration, timeManagerType="discrete-event")
    write(path, simulation)
    return path


def validate(root, mode, baseline=None):
    engine = read(root / "result.json")
    assert engine["engineCompleted"] and not engine["runtimeFailed"] and not any(engine["engineErrors"]), engine
    rows = reports(root)
    data = [row["data"] for row in rows]
    waits = [row["data"] for row in rows if row.get("event_type") == "disruption_wait_interval"]
    removed = [row["data"] for row in rows if row.get("event_type") == "disruption_activity_removed"]
    for wait in waits:
        assert wait["duration_ticks"] == wait["end_tick"] - wait["begin_tick"] >= 0, wait
        assert wait["duration_seconds"] == wait["duration_ticks"], wait
    if mode == "no-route-horizon":
        censored = [w for w in waits if w["horizon_truncated"]]
        assert len(censored) == 1 and censored[0]["scope"] == "recovery" and censored[0]["end_tick"] == 240, censored
        assert censored[0]["duration_ticks"] > 0 and not any(d.get("event_type") == "schedule_complete" for d in data)
        return {"passed": True, "mode": mode, "censoredWaitTicks": censored[0]["duration_ticks"]}
    if mode == "offer-horizon":
        assert len(waits) == 1 and waits[0]["horizon_truncated"] and waits[0]["end_tick"] == 240, waits
        assert waits[0]["duration_ticks"] > 0 and not any(d.get("event_type") == "schedule_complete" for d in data)
        return {"passed": True, "mode": mode, "censoredWaitTicks": waits[0]["duration_ticks"]}
    completed = [d for d in data if d.get("event_type") == "schedule_complete"]
    assert len(completed) == 1 and completed[0]["total_trips"] == 1, completed
    if mode == "terminal-walk":
        trip = [row["data"] for row in rows if row.get("event_type") == "person_trip_metrics"]
        assert len(trip) == 1 and trip[0]["traveled_distance"] == completed[0]["total_distance"] == 400, (trip, completed)
        assert any(row.get("event_type") == "person_schedule_truncated" for row in rows)
        return {"passed": True, "mode": mode, "distance": completed[0]["total_distance"], "completedTrips": 1}
    if mode in ("return", "skip", "offer-plan-once"):
        assert len(removed) == 1, removed
        assert removed[0]["response"] == ("ReturnToOrigin" if mode == "return" else "SkipActivity"), removed
    else:
        assert not removed, removed
    if mode in ("offer-wait", "offer-unknown", "no-route"):
        assert waits and all(not w["horizon_truncated"] for w in waits), waits
    arrivals = [d for d in data if d.get("event_type") == "trip_completed"]
    assert len(arrivals) == 1, arrivals
    assert not any(d.get("was_teleported") or d.get("vaporized") or d.get("completion_reason") == "teleported" for d in data)
    interruptions = [row["data"] for row in rows if row.get("event_type") == "person_journey_interrupted"]
    entries = [d for d in data if d.get("event_type") == "enter_link"]
    leaves = [d for d in data if d.get("event_type") == "leave_link"]
    # One equally short route reaches node 2 first. Its next activity can start
    # there directly; the other route needs another 400 m to reach node 2.
    first_reached_node = interruptions[0]["node_id"] if interruptions else None
    expected_distance = (200 if first_reached_node == 2 else 600) if mode == "skip" else 400
    if mode == "offer-plan-once":
        expected_distance = 200
    assert completed[0]["total_distance"] == expected_distance, completed
    if mode == "baseline":
        assert not interruptions
    elif not mode.startswith("offer-"):
        assert interruptions, (mode, "no interruption observed")
    if mode == "closure":
        assert any(row.get("event_type") == "link_disruption_entry_denied" for row in rows)
        assert not any(d["link_id"] == baseline["first_link"] and d["tick"] < 45 for d in entries)
    if mode in ("slowdown", "blocked"):
        assert leaves[0]["tick"] >= baseline["first_exit"] + (10 if mode == "slowdown" else 20), leaves
    if mode == "return":
        assert interruptions[0]["node_id"] != 1, interruptions
        assert any(d.get("destination_node") == 1 and d.get("origin_node") != 1 for d in data)
        assert any(d.get("final_node") == 1 and d.get("routeLength", 0) > 0 for d in data)
    if mode == "skip":
        assert any(d.get("destination_node") == 2 for d in data)
        assert not any(d.get("event_type") == "activity_start" and d.get("activity_type") == "shopping" for d in data)
    if mode == "no-route":
        assert arrivals[0]["tick"] >= 45, arrivals
        assert all(d["tick"] >= 45 for d in entries)
    if mode.startswith("offer-"):
        offers = [row for row in rows if row.get("event_type") == "link_entry_offer"]
        decisions = [row["data"] for row in rows if row.get("event_type") == "person_entry_decision"]
        assert offers and decisions, (mode, "missing offer or decision")
        expected_links = 1 if mode == "offer-plan-once" else 2
        assert len(entries) == len(leaves) == expected_links, (entries, leaves)
        assert sorted(d["link_id"] for d in entries) == sorted(d["link_id"] for d in leaves)
        actions = [d["action"] for d in decisions]
        if mode == "offer-enter":
            assert actions == ["Enter"] and not interruptions, (actions, interruptions)
            assert entries[0]["link_id"] == baseline["first_link"]
        if mode == "offer-reroute":
            assert actions == ["Reroute"] and not interruptions, (actions, interruptions)
            assert entries[0]["link_id"] != baseline["first_link"]
        if mode == "offer-wait":
            assert actions == ["Wait"] and decisions[0]["reason"] == "AnnouncedClearance", decisions
            assert entries[0]["tick"] >= 20 and not interruptions
        if mode == "offer-unknown":
            assert actions == ["Wait", "Wait", "Enter"], decisions
            assert decisions[-1]["reason"] == "WaitBudgetExhausted" and entries[0]["tick"] >= 21
            assert not interruptions
        if mode == "offer-cooldown":
            assert actions == ["Reroute", "Enter"] and not interruptions, (actions, interruptions)
        if mode == "offer-changed":
            assert actions[0] == "Enter" and interruptions
            assert any(row.get("event_type") == "link_disruption_entry_denied" for row in rows)
            assert not any(d["link_id"] == baseline["first_link"] and 12 <= d["tick"] < 25 for d in entries)
        if mode == "offer-plan-once":
            assert actions == ["ChangePlan", "Enter"] and len(interruptions) == 1, (actions, interruptions)
            assert not any(d.get("event_type") == "activity_start" and d.get("activity_type") == "shopping" for d in data)
    return {"passed": True, "mode": mode, "arrival_tick": arrivals[0]["tick"],
            "distance": completed[0]["total_distance"], "interruptions": len(interruptions),
            "first_link": entries[0]["link_id"], "first_exit": leaves[0]["tick"],
            "measuredWaitTicks": sum(w["duration_ticks"] for w in waits), "removedActivities": len(removed)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path, help="Fresh output directory")
    parser.add_argument("--base-port", type=int, default=35300)
    parser.add_argument("--namespaces", nargs="+", choices=("hybrid", "mobility"), default=["hybrid", "mobility"])
    parser.add_argument("--modes", nargs="+", choices=MODES, default=MODES, help="Baseline is always run first")
    parser.add_argument("--accounted", action="store_true", help="Run entry comparisons through a RoutingService actor")
    args = parser.parse_args()
    engine = Path(__file__).resolve().parents[1]
    scenarios = engine.parent / "htc-scenarios/scripts/scenario"
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    extra = root / "runtime.conf"
    extra.write_text('htc.runtime.mode="single-node"\nhtc.mobility.link-owned-exit=true\nhtc.person.truncate-schedule-beyond-duration=true\n')
    if args.accounted:
        with extra.open("a") as stream:
            stream.write('htc.routing.cache-strategy="accounted"\nhtc.routing.accounted.worker-ids=[900001]\n')
    outcomes = []
    for namespace in args.namespaces:
        baseline = None
        for mode in dict.fromkeys(("baseline", *args.modes)):
            name = f"{namespace}-{mode}"
            simulation = prepare(scenarios / "generate_hybrid_scenario.py", root / name, namespace, mode,
                                 baseline["first_link"] if baseline else None)
            if args.accounted:
                worker_file = simulation.parent / "data/routing_0.json"
                write(worker_file, [{"id": 900001, "typeActor": f"{namespace}.actor.RoutingService",
                                     "data": {"dataType": f"model.{namespace}.entity.state.RoutingServiceState",
                                              "content": {"startTick": 0, "scheduleOnTimeManager": False}}}])
                config = read(simulation)
                config["actorsDataSources"].append({"id": "routing_0", "classType": f"{namespace}.actor.RoutingService",
                                                   "creationType": "LoadBalancedDistributed", "loadingStrategy": "EAGER",
                                                   "entityLifecycle": "STATIC", "dataSource": {"sourceType": "json", "info": {"path": str(worker_file)}}})
                write(simulation, config)
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scenarios / "run_cluster_validation.py"),
                            "--jar", str(args.jar.resolve()), "--simulation", str(simulation), "--output", str(output),
                            "--base-port", str(args.base_port), "--nodes", "1", "--timeout", "45",
                            "--extra-config", str(extra)], env=dict(os.environ, HTC_MODEL_NAMESPACE=namespace),
                           check=True, stdout=subprocess.DEVNULL)
            result = validate(output, mode, baseline)
            if baseline is None:
                baseline = result
            outcomes.append(dict(result, namespace=namespace, accounted=args.accounted))
            write(root / "outcomes.json", outcomes)
            print(json.dumps(outcomes[-1]), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
