# Civil agents and selectable mobility

Civil agents specialize the existing mobility `Person` actor. The scenario label
`civil.actor.Civilian` resolves through `ModelBindings` to one of:

- `civil.coupling.mobility.hybrid.Civilian`, extending `hybrid.actor.Person`;
- `civil.coupling.mobility.mobility.Civilian`, extending `mobility.actor.Person`.

`HTC_MODEL_NAMESPACE=hybrid|mobility` selects the implementation at JVM startup.
Keep the civilian label unchanged when changing mobility. The rest of the scenario
(vehicles, network actors, native state types and references) must still match the
selected namespace, as before. Explicitly selecting the other civilian adapter is
rejected by namespace validation. Both civilian adapters participate in the normal
Person plan preflight, pedestrian-graph demand detection and transit load policies.
Bus-stop line-closure notifications use the passenger's actual actor class.

The actor retains HTC identity, timing, messaging and reporting. `CivilianHandler`
coordinates the lifecycle through `CivilMobilityPort`; `CivilBehavior` implements
social decisions without importing either mobility model. These components do not
create a second actor for the person. The two small adapters translate native plans
and state. `Person` exposes three protected hooks, with inert defaults: before a
mobility wake, on waiting at an activity, and on plan completion. A suspended-wake
flag allows the extension to wait for a correlated environment reply without
advancing mobility. [Epstein decision behavior and local perception](CIVIL_EPSTEIN.md)
are also available through the same adapters.

## Configuration

Civil behavior defaults to **disabled**, including on civilian actors. Ordinary
`Person` actors do not run civil behavior even when global civil defaults are enabled.

Global defaults in `application.conf`, overridable by a HOCON configuration file:

```hocon
htc.model.namespace = "hybrid" # or "mobility"
htc.civil {
  enabled = true
  behavior = "Scheduled"
  evaluation-interval-ticks = 60
  evaluation-start-tick = 0
  evaluation-end-tick = 86400
  participation-tick = 3600
  destination-node-id = 123
  participation-duration-ticks = 600
  resume-policy = "InterruptedActivity" # or "NextActivity"
  keep-alive-after-plan = true
}
```

`HTC_CIVIL_ENABLED` and `HTC_CIVIL_DESTINATION_NODE_ID` also override those global
settings. All times are simulation ticks. The evaluation window is start-inclusive
and end-exclusive. An enabled configuration requires a destination and a trigger
before the evaluation window closes. Intervals and durations must be positive;
unknown behaviors and resume policies fail validation.

For individual agents, put the following inside native `PersonState` content:

```json
{
  "civil": {
    "config": {
      "enabled": true,
      "behavior": "Scheduled",
      "evaluationIntervalTicks": 30,
      "evaluationStartTick": 0,
      "evaluationEndTick": 7200,
      "participationTick": 600,
      "destinationNodeId": 123,
      "participationDurationTicks": 300,
      "resumePolicy": "NextActivity",
      "keepAliveAfterPlan": true
    }
  }
}
```

An explicit `civil` state uses its own configuration; omitted fields use the
`CivilConfig` constructor defaults, **not** a field-by-field merge with HOCON.
If `civil` is absent, a civilian actor materializes the global configuration at
initialization and preserves it in its state. Fresh scenarios should omit runtime
fields (`phase`, wake ticks, continuation, etc.). Existing ordinary Person inputs
remain valid. Scenario generation/UI configuration are not added in this increment.

## Participation and return

`Scheduled` is a deterministic integration behavior, **not Epstein**. At the first
eligible evaluation at or after `participationTick`, it requests participation at
the configured destination. Evaluation occurs while dwelling at an activity;
evaluations due during a journey are deferred until arrival. Civil-only wakes do
not complete a walk, expire a PT wait, or advance the native plan. Decisions do not
interrupt a vehicle leg or outstanding routing/recovery exchange.

The lifecycle is:

```text
Routine -> Outbound -> Present -> Returning -> Completed
```

For `Scheduled`, social status becomes `Active` on departure intent and `Inactive` on leaving
the site. Presence begins only on actual arrival. Participation duration is measured
from arrival, independently of the evaluation interval. One scheduled excursion is
allowed per actor. `originalPlan` is preserved; only the execution cursor changes.

This increment uses native **walking** for the excursion and its return. Normal
plan legs still use the existing mobility handlers. Routes and sidewalk lengths
are checked before changing the plan, and validated routes are reused by the native
walking handler. An unavailable outbound route leaves the routine intact and can
be retried at later evaluations. An unavailable return keeps the person physically
at the site and retries each evaluation interval, even after the decision window
ends. No destination is assigned as a substitute for an unexecuted journey.

Resume policies:

- `InterruptedActivity`: walk back to the interrupted activity and resume its
  original departure deadline, followed by its remaining plan. For a duration-based
  activity, this preserves the departure tick computed on its first arrival.
  If that deadline passed, native minimum dwell applies.
- `NextActivity`: discard the interrupted activity's pending journey to the next
  activity, walk from the site to that next activity and continue its remaining
  plan. If none remains, return to the departure location and finish.

In this increment, `NextActivity` rejects plans containing fixed private-vehicle
legs: skipping their preceding journey could leave the vehicle parked elsewhere.
Use `InterruptedActivity` for those plans, or dynamic mode decisions, which consult
actual vehicle locations. This is checked at preflight and actor initialization.

With `keepAliveAfterPlan=true`, a completed routine remains eligible for civil
decisions until the evaluation end tick. A terminal activity must exist to provide
a physical location. Schedule completion reports and private-vehicle completion
notifications are deferred until the actor finally finishes. A civil excursion
already underway completes its physical return even when the evaluation window
closes. With retention disabled, the normal end-of-plan termination applies.

Civil configuration, phase, continuation, mobility wake and evaluation wake live in
serializable Person state. They follow snapshots and rollback rather than surviving
as independent actor-local mutable fields. Civil reports use HTC `report()`:
`civil_evaluation`, `civil_transition`, `civil_route_unavailable`, and
`civil_return_unavailable`. Native trip and activity reports include the excursion;
its activity purposes are `civil_participation` and `civil_return`.

## Additional behaviors and coupling

`Epstein` implements the decision rule with persistent individual traits and
message-based local perception; see [configuration and limits](CIVIL_EPSTEIN.md).
[Police and road coupling](CIVIL_POLICE_ROADS.md) adds configurable mobile police,
in-place custody and release, and actual-occupancy rules producing owned road
effects. All use shared handlers with adapters for both mobility namespaces.
A new social decision model can implement `CivilBehavior` without duplicating
native mobility actors.

## Validation

```bash
sbt 'testOnly org.interscity.htc.model.civil.*'
```

The shared actor contract runs against both mobility adapters, covering physical
arrival/return, both resume policies, inert disabled behavior, lifecycle retention,
deferred decisions during travel, unreachable routes, serialized snapshots and
native spontaneous-event completion. Configuration tests cover class selection,
namespace rejection, preflight recognition, validation and 64-bit node IDs.

Validation on 2026-12-04:

- Full engine regression with `hybrid` selected: 2,183 tests in 390 suites passed.
- Civil/disruption and native link/car regression:
  154 tests in 22 suites passed with each of `hybrid` and `mobility` selected.
- Ten isolated real-engine runs passed across both namespaces, MESO and MICRO,
  including police custody/release and occupancy-driven road clearance.
- The real civilian class was initialized from raw scenario content and driven
  through native HTC spontaneous messages under both selections.

The focused regression also includes model bindings, bus-stop passenger reporting,
transit load transforms, pedestrian demand and streaming Person preflight. No
urban calibration or distributed civil-population experiment was run.
