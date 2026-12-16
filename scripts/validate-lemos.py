#!/usr/bin/env python3
"""Exercise Lemos decisions, exclusive population and confrontation through real actors."""
import argparse
import copy
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys

walking = runpy.run_path(str(Path(__file__).with_name("validate-spatial-walking.py")))
coupling = runpy.run_path(str(Path(__file__).with_name("validate-civil-coupling.py")))
write, java = walking["write"], walking["java"]
MAIN, OBSERVER = coupling["CIVILIAN"], 900000004


def prepare(root, namespace, mode, function, fight, jail, generator):
    scenario, _, _ = coupling["prepare"](generator, root, namespace, "MESO", False)
    people_path = root / "data/civil_people.json"
    people = json.loads(people_path.read_text())
    main = people[0]["data"]["content"]["civil"]["config"]
    main.update(behavior="Lemos2015", evaluationEndTick=40,
        lemos={"mode": mode, "function": function, "initialLegitimacy": 0.85,
               "individual": {"hardship": 1, "riskAversion": 0}})
    observer = copy.deepcopy(people[0])
    observer["id"] = OBSERVER
    observer["data"]["content"]["civil"]["config"].update(evaluationEndTick=60, evaluationIntervalTicks=1)
    observer["data"]["content"]["civil"]["config"]["lemos"]["individual"]["hardship"] = 0
    write(people_path, people + [observer])
    police_path = root / "data/civil_police.json"
    police = json.loads(police_path.read_text())
    police[0]["data"]["content"]["civilPolice"]["config"].update(minimumJailTicks=jail,
        maximumJailTicks=jail, lemos={"confrontationCycles": fight, "cycleTicks": 1})
    write(police_path, police)
    return scenario


def validate(output, mode, fight, jail):
    result = json.loads((output / "result.json").read_text())
    assert result["engineCompleted"] and not result["runtimeFailed"] and not any(result["engineErrors"]), result
    rows = [json.loads(line) for p in (output / "reports").rglob("*.jsonl") for line in p.read_text().splitlines()]
    def events(label, actor=None):
        return [r["data"] for r in rows if r.get("event_type") == label and
                (actor is None or str(r["data"].get("person_id")) == str(actor))]
    main = events("civil_lemos_decision", MAIN)
    observer = events("civil_lemos_decision", OBSERVER)
    assert main and all(d["active"] for d in main), main
    assert observer and not any(d["active"] for d in observer), observer
    for d in main + observer:
        assert d["q"] + d["a"] + d["f"] + d["j"] == d["population"], d
        assert (d["population"] in (1, 2) if mode == "Agents" else d["population"] == 2), d
        assert d["mode"] == mode and 0 <= d["legitimacy"] <= 0.85, d
    begin = events("civil_confrontation_started", MAIN)
    jailed, released = events("civil_detained", MAIN), events("civil_released", MAIN)
    assert len(jailed) == len(released) == 1, (jailed, released)
    assert jailed[0]["tick"] == 40 + fight and released[0]["tick"] == 40 + fight + jail, (jailed, released)
    assert len(begin) == bool(fight), begin
    if fight:
        assert begin[0]["tick"] == 40, begin
        fighting = [d for d in observer if 40 < d["tick"] < 40 + fight]
        assert fighting and all(d["f"] == 1 and d["j"] == 0 and d["police"] == 0 for d in fighting), fighting
        started = events("police_confrontation_started")
        finished = events("police_confrontation_finished")
        assert len(started) == len(finished) == 1 and finished[0]["tick"] == 40 + fight, (started, finished)
    if jail:
        held = [d for d in observer if 40 + fight < d["tick"] < 40 + fight + jail]
        assert held and all(d["j"] == 1 and d["f"] == 0 for d in held), held
    else:
        assert not any(d["j"] for d in observer), observer
    captures = [d for d in events("civil_arrest_outcome") if d["accepted"]]
    assert len(captures) == 1 and int(captures[0]["target_id"]) == MAIN, captures
    if mode == "None":
        assert all(d["legitimacy"] == 0.85 for d in main + observer), main + observer
    assert not events("person_trip_aborted")
    assert any(d["phase"] == "Completed" for d in events("civil_transition", MAIN))
    return {"passed": True, "mode": mode, "confrontation_ticks": fight, "jail_ticks": jail,
            "capture_tick": 40, "jail_start_tick": jailed[0]["tick"], "release_tick": released[0]["tick"],
            "main_evaluations": len(main), "observer_evaluations": len(observer),
            "exclusive_populations": sorted({(d["q"], d["a"], d["f"], d["j"]) for d in observer})}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=30500)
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
    cases = [("global-fight", "Global", "WeightedAverage", 4, 5),
             ("global-immediate", "Global", "GeometricMean", 0, 5),
             ("agents-zero-jail", "Agents", "SystemSupport", 4, 0),
             ("fixed-zero", "None", "Justification", 0, 0)]
    for namespace in ("hybrid", "mobility"):
        for label, mode, function, fight, jail in cases:
            name = f"{namespace}-{label}"
            scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
            scenario = prepare(root / name, namespace, mode, function, fight, jail, scripts / "generate_hybrid_scenario.py")
            output = root / f"run-{name}"
            subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
                "--simulation", str(scenario), "--output", str(output), "--nodes", "1", "--base-port",
                str(args.base_port + len(outcomes) * 100), "--timeout", "60", "--extra-config", str(extra)],
                check=True, stdout=subprocess.DEVNULL, env=scoped)
            outcomes.append(dict(validate(output, mode, fight, jail), namespace=namespace, function=function, scenario=name))
            write(root / "outcomes.json", {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "outcomes": outcomes})
            print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
