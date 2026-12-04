# Civil policing and road coupling

Civil behavior shares its decision, policing and coupling handlers across both
mobility implementations. Select `HTC_MODEL_NAMESPACE=hybrid|mobility` at JVM
startup. Scenario aliases `civil.actor.Civilian`, `civil.actor.Police` and
`civil.actor.CivilEnvironment` remain stable. Civilian and Police are shallow
subclasses of the selected native Person; walking, transit and normal plans use
that model's existing machinery.

This is an urban adaptation of Epstein's rule A, not a replication of the random
lattice experiment. Police move through native plans or configured walking patrols.
Custody immobilizes an active, stationary civilian at its current node; it does not
transport the person to a prison. Arrest selection and jail duration are seeded.
Jail duration has a positive minimum so release is a future simulation event.

## Configuration layers

Global defaults live in `htc.civil`, `htc.civil.police` and
`htc.civil.road-coupling` in `src/main/resources/application.conf`.
JSON per-entity configuration uses camelCase:

| Entity | Configuration field | Default |
|---|---|---|
| Civilian (`PersonState`) | `civil.config`, including `detention` | Civil behavior disabled |
| Police (`PersonState`) | `civilPolice.config` | Police behavior disabled |
| Environment (`CivilEnvironmentState`) | `arrestsEnabled`, `roadCoupling` | Arrests and road effects disabled |
| Link (`LinkState`) | `dynamicDisruptionConfig` | Dynamic effects disabled |

A supplied per-entity config is a complete object with case-class defaults for
omitted fields; it is not merged field by field with global HOCON defaults.
Enable the corresponding entity configuration explicitly. Native Person actors
remain ordinary people even when civil defaults are enabled.

[Example settings](examples/civil/police-road-settings.json) collect the four
configuration objects. Copy `civilianConfig` into `civil.config`, `policeConfig`
into `civilPolice.config`, `environmentState` into the environment content, and
`linkDynamicDisruptionConfig` into the Link's `dynamicDisruptionConfig`.
Replace the example IDs with real nodes, links and an environment ID in the
scenario. Police and civilians still need native Person plans. This settings
file is not a standalone scenario; the validation script below generates one.

## Police and custody

Police config fields (global HOCON uses kebab-case):

| Fields | Meaning / default |
|---|---|
| `enabled`, `environment` | Opt in; environment `{id, actorType}` required when enabled |
| `actionStartTick`, `actionEndTick`, `actionIntervalTicks` | Window `[0,86400)`, interval 60 |
| `vision`, `requireSameNode` | `Neighborhood` or `CoLocated`; same-node arrest required by default |
| `targetSelection`, `seed` | `Uniform` or `LowestId`; deterministic seed 0 |
| `arrestProbability` | Probability of attempting an arrest per action, 1 |
| `minimumJailTicks`, `maximumJailTicks` | Inclusive seeded duration range, 1 to 300 |
| `patrolNodes` | Optional node sequence after the native plan finishes, empty |
| `patrolDwellTicks`, `patrolRetryTicks` | Dwell/retry interval, both 60 |
| `keepAliveAfterPlan` | Retain until action window ends, true |

Police actions occur at safe stationary activity points; they do not interrupt
native travel. Actual stationary on-duty officers contribute to neighborhood
perception, in addition to explicitly configured exogenous deployments. Do not
represent the same officer in both forms unless double counting is intended.

Set `arrestsEnabled: true` on the environment. It reserves a visible active target
before asking the victim to accept detention, so simultaneous officers cannot
successfully arrest the same person twice. Requests and replies are correlated;
duplicates do not extend custody. A victim may reject a stale target, unsafe native
movement state or excessive duration. Pending obligations live in serializable
state, including the native core reply correlation.

Civilian `detention` fields are `enabled` (true), `maximumDurationTicks` (86400),
`releasePolicy` (`ReturnToRoutine` or `ReevaluateAtLocation`) and `activityClock`
(`KeepDeadline` or `PauseActivity`). The first release policy ends the civil stay
and lets the existing return/routine machinery resume. The second permits a new
social evaluation at the current location. `PauseActivity` shifts the stored
activity and participation deadlines by time held; `KeepDeadline` preserves them.
Custody is excluded from active crowd counts and release occurs at its exact tick.

## Occupancy to road effects

An environment rule counts actual stationary civilians in participation phase
`Present`, using observations strictly before the evaluation tick. Activation
intent alone cannot close a road. `ActivePresent` additionally requires active
social status; `AllPresent` includes inactive participants still physically there.
Detained people are excluded in both modes.

`roadCoupling` fields are `enabled`, `intervalTicks` (10), `beginTick` (0),
`endTick` (86400), `activationDelayTicks` (1), `leaseTicks` (30),
`retryRejectedUpdates` (false), and `rules` (empty). Enabled coupling requires rules.
The lease must cover the interval plus activation delay. Effects start strictly
in the future, expire without renewal, and are cleared at the end of the window.

Each rule has:

| Fields | Meaning / default |
|---|---|
| `id`, `nodeIds`, `targets` | Unique channel, occupied sites, `{linkId, actorType}` targets |
| `activationCount`, `clearanceCount` | Thresholds 10 and 5; clearance must be lower |
| `activationHoldTicks`, `clearanceHoldTicks` | Continuous threshold duration, both 0 |
| `minimumActiveTicks` | Minimum active duration before normal clearance, 0 |
| `count` | `ActivePresent` or `AllPresent` |
| `restriction` | Road effect template; default closes entry |

The restriction supports `cause` (`Demonstration`, `Strike`, `Riot`, etc.),
`closeEntry`, `blockPassage`, `speedFactor`, `closedLanes`, `announceClearance`,
`fromPositionMeters`, `toPositionMeters`, `affectedLanes` and
`visibilityDistanceMeters`. These use the existing RoadDisruption validations and
physics. A strike is currently a configured road cause; a separate labor
participation decision model can implement the shared CivilBehavior interface.

A Link must explicitly authorize the producing environment:

```json
{
  "dynamicDisruptionConfig": {
    "enabled": true,
    "allowedSources": [{"id": 900000001, "classType": "civil.actor.CivilEnvironment"}]
  }
}
```

Updates belong to a producer and rule channel, carry monotonic revisions, and
receive acknowledgments. Clearing one rule preserves scheduled incidents and
other producers. Renewal extends the existing live segment; changed/cleared
segments preserve past speed history. Rejections are reported; with retries
disabled, accepted sibling links are cleared and leases bound residual effects.

Dynamic effects currently support Car traversal on full-link MESO and spatial
MICRO. MESO capacity mode and delegated MICRO scheduling are rejected; MICRO
requires `microEntry.enabled=true`. Links opted into dynamic effects track cars
already inside before the first incident. Changed traversal timing reschedules
those cars when early clearance permits an earlier exit, for both MESO exit
owners. Routing uses each car's existing local disruption knowledge; this does
not broadcast omniscient closures or mutate a global route cache.

## Reproducible checks

```bash
sbt 'testOnly org.interscity.htc.model.civil.* org.interscity.htc.model.disruption.*'
sbt 'set assembly / test := {}' assembly
python3 scripts/validate-civil-coupling.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.0.jar \
  --output-root /tmp/htc-civil-validation
```

The script requires the sibling `htc-scenarios` repository. It creates fresh input
and output directories and runs isolated single-node JVMs without shared services.
The generated scenarios are also complete configuration examples. The default
matrix compares coupled and uncoupled runs in both namespaces: native MESO in
`hybrid`, each MESO exit owner in `mobility`, and MICRO in both.
Assertions cover native completion, exact custody/release,
accepted owned updates, real traffic delay and early clearance before lease
expiry. `outcomes.json` records results and the jar SHA-256. These bounded cases
validate integration, not urban calibration or lattice-model equivalence.

Reports include `police_arrest_result`, `civil_arrest_outcome`, `civil_detained`,
`civil_released`, `civil_road_update_result`, `link_owned_disruption_updated` and
the existing civil, trip and activity reports. All use HTC `report()`.

## Engine evidence (2026-12-04)

All ten isolated runs completed without engine errors. In both namespaces:

| Road mode | Uncoupled arrival tick | Coupled arrival tick | Distance |
|---|---:|---:|---:|
| MESO | 52 | 76 | 400 m |
| MICRO | 53 | 79 | 400 m |

Both MESO exit owners in `mobility` produced the same result. Every case detained
the civilian at tick 40 and released it at tick 50. Coupled cases activated the
restriction at tick 19 and cleared it at tick 43, ahead of the renewed expiry at
140. The node-local scheduler also discards obsolete additive wakes belonging to
actors whose terminal retirement has committed; this prevents an old lease wake
from dispatching to an already completed car. A separate actor regression covers
retirement while future wakes remain queued.

Final full engine regression: 2,183 tests in 390 suites passed with `hybrid`
selected. The civil/disruption and native link/car selection passed 154 tests
in 22 suites with each namespace selected. Scheduler-specific checks passed
12 tests in two suites; the final full regression includes these checks.
