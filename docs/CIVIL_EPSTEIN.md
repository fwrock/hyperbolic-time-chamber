# Epstein decision behavior on HTC mobility

Select `behavior = "Epstein"` to run the civilian decision rule on either mobility
implementation. It implements **rule A and local perception**, adapted to
activity-based movement. Autonomous police, custody/release and occupancy-driven
road effects are available through [configurable coupling](CIVIL_POLICE_ROADS.md).
This remains an urban adaptation rather than a reproduction of random lattice movement.

## Decision rule

For hardship `H`, legitimacy `L`, risk aversion `R`, visible police `C` and other
active citizens `A_other`:

```text
G = H × (1 − L)
A = A_other + 1
P = 1 − exp(−k × C / A)
N = R × P
active iff G − N > T
```

The observing citizen is excluded from the environment count and included once
as a prospective active citizen in the denominator. The default `k = log(10)`
gives `P = 0.9` for one cop and one prospective active citizen. The default threshold
is `0.1`, with a strict comparison. These are decision quantities; `P` does not
directly trigger an arrest; autonomous police use their own configured action process.

The default `Continuous` formula follows
[Epstein (2002), Model I](https://www.pnas.org/doi/10.1073/pnas.092080199).
`NetLogoFloor` explicitly substitutes `floor(C/A)` in the exponent, following the
[NetLogo Rebellion adaptation](https://ccl.northwestern.edu/netlogo/models/Rebellion).
Results from the two variants must be identified separately.

Hardship and risk aversion are fixed per agent. Explicit values must lie in `[0,1]`.
Omitted values are generated in `[0,1)` by a deterministic, independently salted
mapping of the scenario seed and numeric person ID. The generated traits are stored
in `CivilState` and are not redrawn at evaluations, migration or rollback. The same
seed and person IDs reproduce traits independently of actor creation/evaluation order.

## Environment and vision

Add a `civil.actor.CivilEnvironment` source and reference its numeric ID from the
civilians. The actor is independent of the selected mobility namespace and stores
presence publications in ordinary HTC actor state. There is no process-local
population registry, wall-clock timer or blocking query.

Vision is an explicit node-neighborhood mapping. For an observer at node `1`,
`"neighborhoods": {"1": {"nodes": [1, 2, 3]}}` makes those three nodes visible.
The observer's own node is always included. Missing mappings default to co-location
at the same node. This is a topological scenario definition, not an implicit metric
radius or a reproduction of lattice vision. Configure the map from the intended
urban neighborhood definition.

Counts include other **stationary, socially active** civilians in visible nodes.
Travelers and inactive agents are excluded. Observations of travelers' locations
are not inferred from a stale activity node. Activity arrival, departure, social
state changes and episode transitions publish presence through normal HTC messages.
`Scheduled` civilians can also publish to the same environment when configured
with an environment reference.

Each query at tick `t` reads citizen publications strictly before `t`. Two distinct
publication ticks per member are retained, replacing earlier publications from the
same tick. Thus, delivery order between different agents' same-tick publications
cannot change the neighborhood count. Exogenous police deployments and legitimacy
changes are known scenario inputs and apply at their configured tick boundaries.
An initial `members` entry may use tick `-1` to represent pre-simulation presence;
normal scenarios can leave `members` empty and let actors publish their own state.

This first environment scans its member histories for a query. It is intended for
bounded civil populations; no city-scale throughput claim or distributed population
benchmark is made. Spatial indexing can be added without changing the observation
protocol.

## Mobility and reply contract

Evaluations occur at safe activity boundaries or while dwelling. During a journey,
the next evaluation is deferred to arrival. An evaluation queries the environment
and explicitly suspends the mobility wake. The reply is checked against:

- the configured environment ID and class;
- a persisted model request ID, node and query tick;
- the HTC awaited-reply sequence.

Unknown, stale and duplicate replies leave the current wait intact. The model-level
ID also distinguishes consecutive requests in legacy execution with sequence zero.
The pending request, counter, traits and last assessment are serializable state;
HTC also snapshots the corresponding awaited-reply obligation.

An active decision requests a physical journey to the configured site. If no route
exists, the agent can remain socially active at its current activity without being
reported as present at the site. A quiet decision ends a current participation and
requests a physical return. `Completed` agents may participate again at later
evaluations. Native walking executes excursions and returns, as in `Scheduled`.

The configured participation duration is a maximum episode duration for this
adaptation. Risk can end participation earlier; a later active evaluation can start
a new episode. A return must restore the routine activity before another episode
can replace its plan. The default resume policy preserves fixed private-vehicle
plans; `NextActivity` retains its existing restriction on such plans.

`participationTick` is a `Scheduled` trigger and is ignored by `Epstein`.
`evaluationStartTick`, `evaluationEndTick`, interval, destination, maximum episode
duration, retention and resume policy remain common civil settings.

## Configuration

Global HOCON defaults for actors without explicit `civil` state:

```hocon
htc.civil {
  enabled = true
  behavior = "Epstein"
  environment-id = 9000
  environment-creation-type = "LoadBalancedDistributed"
  destination-node-id = 1
  evaluation-interval-ticks = 60
  evaluation-end-tick = 7200
  participation-duration-ticks = 7200
  epstein {
    hardship = null       # derive from seed and person ID
    risk-aversion = null  # derive independently
    threshold = 0.1
    arrest-scale = 2.302585092994046
    risk-formula = "Continuous"
    seed = 42
  }
}
```

`HTC_CIVIL_ENVIRONMENT_ID` also selects the environment ID. It must identify an
environment actor loaded into the same simulation, with the matching creation type.
Explicit per-person `civil.config` replaces global defaults as described in the
[civil model guide](CIVIL_MODEL.md); its additional fields are `environment` and
`epstein`, using camelCase names such as `riskAversion` and `riskFormula`.

Example source files:

- [Environment](examples/civil/epstein-environment.json): legitimacy starts at zero
  and changes at tick 3,600; one local cop is present on `[900, 1800)`.
- [Civilian](examples/civil/epstein-person.json): fixed traits make activation,
  withdrawal and reactivation observable without random population variation.

Attach them as separate actor data sources to an existing scenario:

```json
[
  {"id":"civil-environment","classType":"civil.actor.CivilEnvironment",
   "creationType":"LoadBalancedDistributed",
   "dataSource":{"sourceType":"json","info":{"path":"epstein-environment.json"}}},
  {"id":"civil-people","classType":"civil.actor.Civilian",
   "creationType":"LoadBalancedDistributed",
   "dataSource":{"sourceType":"json","info":{"path":"epstein-person.json"}}}
]
```

Replace node `1` with a node in that scenario, and ensure IDs `9000`/`9001` do not
collide with existing actors. For `mobility`, retain both actor labels and select
`HTC_MODEL_NAMESPACE=mobility`; use native mobility metadata/references for the rest
of the scenario. The example's person `dataType` names `hybrid` and should match
that choice. These files are attachable examples, not a standalone city package.

Reports use HTC `report()`: `civil_epstein_decision` includes grievance, arrest
probability, net risk, observed counts, legitimacy and observation tick;
`civil_social_state_changed` records activation independently of physical movement.
Existing phase, route, trip and activity reports remain available.

## Police and road integration

See [police, custody and owned road effects](CIVIL_POLICE_ROADS.md) for all
parameters and a reproducible engine fixture. Exogenous police deployments remain
available alongside mobile police. The decision rule and occupancy-to-road rules
are independently configurable and tested. Lattice-baseline validation and urban
calibration remain separate research work.

## Validation

On 2026-12-04, the complete engine regression with `hybrid` selected passed
2,183 tests in 390 suites. Civil/disruption and native link/car tests passed
154 tests in 22 suites with each namespace selected. This includes native
integration and interaction-frame serialization. Ten isolated engine runs also
passed police custody/release and dynamic road coupling in MESO and MICRO;
see [results and reproduction](CIVIL_POLICE_ROADS.md).

Coverage includes rule boundaries, both risk formulas, self-inclusion, seeded
traits, 64-bit vision nodes, same-tick publication ordering, police/legitimacy
boundaries, legacy zero-sequence stale replies, pending-wait snapshot restoration,
unreachable destinations, early withdrawal and repeated participation. Real
civilian and environment actors exchange native HTC messages in the integration
test. No distributed civil-population or calibrated urban experiment was run.

```bash
HTC_MODEL_NAMESPACE=hybrid sbt test
HTC_MODEL_NAMESPACE=mobility sbt 'testOnly org.interscity.htc.model.civil.*'
```
