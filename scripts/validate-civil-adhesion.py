#!/usr/bin/env python3
"""Exercise independent adhesion and estimated departure timing with real TM/HAR actors."""
import argparse
from dataclasses import asdict
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys

base = runpy.run_path(str(Path(__file__).with_name("validate-har-integrated.py")))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "htc-locations"))
from htc_locations.civil_timing import ArrivalDistribution, ParticipationEvent, RoutineWindow, plan_participation


def prepare(root, namespace, jar, generator, env):
    scenario, expected = base["prepare"](root, namespace, jar, generator, env)
    path = root / "data/civil_people.json"
    people = json.loads(path.read_text())
    event = ParticipationEvent("integrated-protest", 9, 53, expected["site"], 6.875, 3.875,
                               speed_mps=1.4, horizon_end_tick=160)
    timing = plan_participation(person_id=base["RETURNER"], namespace=namespace, seed=42,
        event=event, distribution=ArrivalDistribution(0, 0),
        routine_windows=[RoutineWindow(2, 120, expected["origin"], 0.875, 3.875)])
    assert timing.status == "planned" and timing.departure_tick == 4, timing
    for person in people:
        config = person["data"]["content"]["civil"]["config"]
        if person["id"] == base["RETURNER"]:
            config.update(timing.civil_config_patch)
            config.update(plannedParticipation=False, participationDurationTicks=9999, evaluationEndTick=12)
        elif person["id"] == base["CAPTURED"]:
            config.update(plannedParticipation=False, evaluationStartTick=6,
                          adhesion=dict(kind="Probability", probabilityPerEvaluation=1, seed=73))
    base["write"](path, people)
    base["write"](root / "timing-plan.json", asdict(timing))
    return scenario, expected, timing


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--output-root", required=True, type=Path)
    parser.add_argument("--base-port", type=int, default=27600)
    parser.add_argument("--namespaces", nargs="+", choices=("hybrid", "mobility"), default=("hybrid", "mobility"))
    args = parser.parse_args()
    root = args.output_root.resolve()
    root.mkdir(parents=True, exist_ok=False)
    jar = args.jar.resolve()
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    contracts = root / "contracts"
    env = dict(os.environ, HTC_CONFIGURATION_SCHEMAS_DIR=str(contracts))
    os.environ["HTC_CONFIGURATION_SCHEMAS_DIR"] = str(contracts)
    base["java"](jar, "org.interscity.htc.core.util.scenario.ScenarioContractExport", contracts, env)
    base["java"](jar, "org.interscity.htc.core.modelbinding.ModelCatalogExport", contracts / "models", env)
    scripts = Path(__file__).resolve().parents[2] / "htc-scenarios/scripts/scenario"
    extra = root / "runtime.conf"
    extra.write_text('htc.runtime.mode="single-node"\nhtc.routing.cache-strategy="disabled"\n')
    outcomes = []
    for namespace in args.namespaces:
        scoped = dict(env, HTC_MODEL_NAMESPACE=namespace)
        scenario, expected, timing = prepare(root / namespace, namespace, jar,
            scripts / "generate_hybrid_scenario.py", scoped)
        output = root / f"run-{namespace}"
        subprocess.run([sys.executable, str(scripts / "run_cluster_validation.py"), "--jar", str(jar),
            "--simulation", str(scenario), "--output", str(output), "--nodes", "1", "--base-port",
            str(args.base_port + len(outcomes) * 100), "--timeout", "90", "--extra-config", str(extra)],
            check=True, stdout=subprocess.DEVNULL, env=scoped)
        assert hashlib.sha256(jar.read_bytes()).hexdigest() == digest, "JAR changed during validation"
        result = base["validate"](output, expected)
        rows = [json.loads(line) for p in (output / "reports").rglob("*.jsonl") for line in p.read_text().splitlines()]
        decisions = [r["data"] for r in rows if r.get("event_type") == "civil_adhesion_accepted"]
        assert len(decisions) == 2, decisions
        assert {(int(d["person_id"]), d["tick"], d["policy"]) for d in decisions} == {
            (base["RETURNER"], 4, "Scheduled"), (base["CAPTURED"], 6, "Probability")}, decisions
        present = next(t["tick"] for t in result["returner_transitions"] if t["phase"] == "Present")
        returning = next(t["tick"] for t in result["returner_transitions"] if t["phase"] == "Returning")
        assert present == 17 > timing.desired_arrival_tick and returning == timing.civil_config_patch["eventEndTick"], result
        outcomes.append(dict(result, namespace=namespace, timing=asdict(timing), adhesion_decisions=decisions,
                             actual_arrival_tick=present, absolute_return_tick=returning))
        base["write"](root / "outcomes.json", dict(jar_sha256=digest, outcomes=outcomes))
        print(json.dumps(outcomes[-1]), flush=True)


if __name__ == "__main__":
    main()
