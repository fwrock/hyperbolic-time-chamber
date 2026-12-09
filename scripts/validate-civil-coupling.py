#!/usr/bin/env python3
"""Bounded real-engine checks for police custody and civil-owned road disruptions.

Uses fresh scenario/output directories, an isolated single-node JVM per case and
no shared services. Requires the sibling htc-scenarios validation launcher.
"""

import sys as _contract_sys
from pathlib import Path as _ContractPath
_contract_sys.path.insert(0, str(_ContractPath(__file__).resolve().parent))
from scenario_contracts import is_simulation, read_simulation, write_scenario


import argparse
import copy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

WORLD, CIVILIAN, POLICE = 900000001, 900000002, 900000003


def read(path):
    value = json.loads(path.read_text())
    return read_simulation(path) if is_simulation(value) else value


def write(path, value):
    if is_simulation(value):
        return write_scenario(path, value)
    path.write_text(json.dumps(value, indent=2) + "\n")


def source(root, filename, actor_class, data_type, actor_id, content):
    path = root / "data" / filename
    write(path, [{"id": actor_id, "name": filename, "typeActor": actor_class,
                  "creationType": "LoadBalancedDistributed", "data": {"dataType": data_type, "content": content}}])
    return {"id": path.stem, "classType": actor_class, "creationType": "LoadBalancedDistributed",
            "loadingStrategy": "EAGER", "entityLifecycle": "STATIC",
            "dataSource": {"sourceType": "json", "info": {"path": str(path)}}}


def prepare(generator, root, namespace, mode, coupled):
    subprocess.run([sys.executable, str(generator), "--output-dir", str(root), "--rows", "2", "--cols", "2",
                    "--num-persons", "1", "--num-cars", "1", "--num-bicycles", "0", "--num-motorcycles", "0",
                    "--num-bus-lines", "0", "--num-subway-lines", "0", "--micro-count", "0", "--num-activities", "2",
                    "--model", namespace], check=True, stdout=subprocess.DEVNULL)
    links = read(root / "data/links_0.json")
    first = next(link for link in links if link["data"]["content"]["from"] == 1)
    middle = first["data"]["content"]["to"]
    second = next(link for link in links if link["data"]["content"]["from"] == middle and link["data"]["content"]["to"] == 4)
    for link in links:
        link["data"]["content"].update(length=200, speedLimit=36, freeSpeed=36)
    first_state = first["data"]["content"]
    first_state["dynamicDisruptionConfig"] = {"enabled": True,
        "allowedSources": [{"id": WORLD, "classType": "civil.actor.CivilEnvironment"}]}
    if mode == "MICRO":
        first_state.update(simulationMode="MICRO", lanes=1, microTimeStep=0.1, microTicksPerGlobalTick=10,
                           microEntry={"enabled": True})
    write(root / "data/links_0.json", links)
    city = read(root / "data/city_map.json")
    for edge in city["edges"]:
        edge["label"]["length"] = 200
        edge["weight"] = 200
    write(root / "data/city_map.json", city)

    cars = read(root / "data/cars_0.json")
    car = copy.deepcopy(cars[0])
    assert car["id"] not in (WORLD, CIVILIAN, POLICE)
    for field in ("relationships", "dependencies"):
        if isinstance(car.get(field), dict):
            car[field].pop("owner", None)
    car["data"]["content"].update(startTick=10, scheduleOnTimeManager=True, origin=1, destination=4,
        status="Start", precomputedRoute=[{"linkId": first["id"], "nodeId": middle},
                                           {"linkId": second["id"], "nodeId": 4}])
    write(root / "data/cars_0.json", [car])
    write(root / "data/persons_0.json", [])

    environment = {"legitimacy": 0.0, "arrestsEnabled": True, "neighborhoods": {"1": {"nodes": [1]}},
        "roadCoupling": {"enabled": coupled, "intervalTicks": 2, "beginTick": 0, "endTick": 120,
            "activationDelayTicks": 1, "leaseTicks": 100, "rules": [{"id": "site",
                "nodeIds": [1], "targets": [{"linkId": first["id"]}], "activationCount": 1, "clearanceCount": 0,
                "restriction": {"cause": "Demonstration", "blockPassage": True}}]}}
    person = {"originalPlan": [{"kind": "Activity", "activityType": "home", "nodeId": 1,
                "endTime": {"kind": "AtTick", "tick": 200}}],
        "civil": {"config": {"enabled": True, "behavior": "Epstein", "environment": {"id": WORLD},
            "evaluationIntervalTicks": 5, "evaluationStartTick": 15, "evaluationEndTick": 45,
            "destinationNodeId": 1, "participationDurationTicks": 100,
            "epstein": {"hardship": 1.0, "riskAversion": 0.0},
            "detention": {"enabled": True, "maximumDurationTicks": 60,
                "releasePolicy": "ReturnToRoutine", "activityClock": "KeepDeadline"}}}}
    police = {"originalPlan": [{"kind": "Activity", "activityType": "police_station", "nodeId": 1,
                "endTime": {"kind": "AtTick", "tick": 200}}],
        "civilPolice": {"config": {"enabled": True, "environment": {"id": WORLD},
            "actionStartTick": 40, "actionEndTick": 60, "actionIntervalTicks": 60,
            "targetSelection": "LowestId", "requireSameNode": True, "minimumJailTicks": 10,
            "maximumJailTicks": 10, "seed": 42}}}
    simulation = read_simulation(root / "simulation.json")
    simulation.update(endTick=240, duration=240, timeManagerType="discrete-event")
    simulation["actorsDataSources"] += [
        source(root, "civil_environment.json", "civil.actor.CivilEnvironment",
               "model.civil.entity.state.CivilEnvironmentState", WORLD, environment),
        source(root, "civil_people.json", "civil.actor.Civilian", f"model.{namespace}.entity.state.PersonState", CIVILIAN, person),
        source(root, "civil_police.json", "civil.actor.Police", f"model.{namespace}.entity.state.PersonState", POLICE, police)]
    write_scenario(root / "simulation.json", simulation)
    return root / "simulation.json", first["id"], car["id"]


def validate(output, coupled, first, car_id, baseline=None):
    result = read(output / "result.json")
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for path in (output / "reports").rglob("*.jsonl") for line in path.read_text().splitlines()]
    def events(label):
        return [row["data"] for row in rows if row.get("event_type") == label]
    detained, released = events("civil_detained"), events("civil_released")
    assert len(detained) == len(released) == 1, (detained, released)
    assert detained[0]["tick"] == 40 and released[0]["tick"] == 50, (detained, released)
    assert detained[0]["node_id"] == released[0]["node_id"] == 1, (detained, released)
    assert detained[0]["arrest_id"] == released[0]["arrest_id"], (detained, released)
    arrest = [d for d in events("civil_arrest_outcome") if d["accepted"]]
    assert len(arrest) == 1 and int(arrest[0]["target_id"]) == CIVILIAN, arrest
    trips = [d for d in events("journey_completed") if int(d.get("car_id", -1)) == car_id]
    assert len(trips) == 1 and trips[0]["reached_destination"] and trips[0]["total_distance"] == 400, trips
    assert not any(d.get("completion_reason") in ("teleported", "simulation_time_exceeded") for d in trips), trips
    owned = events("link_owned_disruption_updated")
    rejections = [d for d in events("civil_road_update_result") if not d["accepted"]]
    assert not rejections, rejections
    if coupled:
        activated = [d for d in owned if d["active"]]
        cleared = [d for d in owned if not d["active"]]
        assert activated and len(cleared) == 1, owned
        assert activated[0]["effective_tick"] == 19 and cleared[0]["effective_tick"] == 43, owned
        assert all(int(d["link_id"]) == first for d in owned), owned
        assert trips[0]["tick"] > baseline["arrival_tick"], (trips, baseline)
        # Renewal advertised a much later expiry; clearance must let the admitted car finish early.
        assert trips[0]["tick"] < max(d["valid_until_tick"] for d in activated), trips
    else:
        assert not owned, owned
    return {"passed": True, "arrival_tick": trips[0]["tick"], "distance_m": trips[0]["total_distance"],
            "custody_begin": detained[0]["tick"], "custody_end": released[0]["tick"],
            "owned_updates": len(owned), "car_id": car_id, "first_link": first}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=53100)
    parser.add_argument("--timeout", type=float, default=60)
    parser.add_argument("--namespaces", nargs="+", choices=("hybrid", "mobility"), default=["hybrid", "mobility"])
    parser.add_argument("--road-modes", nargs="+", choices=("MESO", "MICRO"), default=["MESO", "MICRO"])
    parser.add_argument("--meso-exit-owners", nargs="+", choices=("link", "car"), default=["link", "car"])
    args = parser.parse_args()
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    scripts = Path(__file__).resolve().parents[2] / "htc-scenarios/scripts/scenario"
    outcomes = []
    for namespace in args.namespaces:
        for mode in args.road_modes:
            owners = args.meso_exit_owners if mode == "MESO" and namespace == "mobility" else ["car" if mode == "MESO" else "link"]
            for owner in owners:
                baseline = None
                for coupled in (False, True):
                    name = f"{namespace}-{mode.lower()}-{owner}-{'coupled' if coupled else 'baseline'}"
                    simulation, first, car_id = prepare(scripts / "generate_hybrid_scenario.py", root / name, namespace, mode, coupled)
                    extra = root / f"{name}.conf"
                    extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n'
                        f'htc.mobility.link-owned-exit={str(owner == "link").lower()}\n'
                        'htc.mobility.micro-delegated-scheduling=false\nhtc.report-manager.kafka.micro-update-report-every=1\n')
                    output = root / f"run-{name}"
                    subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(args.jar.resolve()),
                        "--simulation", str(simulation), "--output", str(output), "--base-port", str(args.base_port),
                        "--nodes", "1", "--timeout", str(args.timeout), "--extra-config", str(extra)],
                        env=dict(os.environ, HTC_MODEL_NAMESPACE=namespace), check=True, stdout=subprocess.DEVNULL)
                    outcome = validate(output, coupled, first, car_id, baseline)
                    if not coupled:
                        baseline = outcome
                    outcomes.append(dict(outcome, namespace=namespace, road_mode=mode, meso_exit_owner=owner, coupled=coupled))
                    write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(args.jar.read_bytes()).hexdigest(), "outcomes": outcomes})
                    print(json.dumps(outcomes[-1]), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
