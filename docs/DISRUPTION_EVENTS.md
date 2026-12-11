# Disruption events and journey recovery

The implementation supports **car trips on plain MESO and physical MICRO road links**, in both
the `mobility` and `hybrid` namespaces. It separates physical link conditions,
local traveler knowledge, and the Person's response. Existing scenarios without
disruptions retain their normal traversal path.

## Scenario configuration

Add `disruptions` to a Link's `data.content`:

```json
{
  "disruptions": [
    {
      "id": "flood-main-road",
      "cause": "Flood",
      "beginTick": 30,
      "endTick": 60,
      "speedFactor": 0.5,
      "closeEntry": false,
      "blockPassage": false,
      "closedLanes": [],
      "announceClearance": false
    }
  ]
}
```

Times are simulation ticks. Intervals include `beginTick` and exclude `endTick`.
Causes are `Flood`, `Accident`, `Roadblock`, `Demonstration`, `Strike`, `Riot`, and
`Other`. The cause is descriptive: physical behavior follows the explicit effects.

- `closeEntry` denies new entry and permits existing occupants to drain.
- `blockPassage` denies entry and stops progress throughout the link.
- `speedFactor` is in `(0, 1]` and scales nominal MESO progress. Use
  `blockPassage` for a stop rather than a zero speed factor.
- `closedLanes` contains zero-based lane IDs. The union of simultaneous closures
  blocks passage when it covers all lanes. Partial lane closures are recorded but
  do not yet change MESO throughput; configure a speed factor if degradation is
  required. This is not a calibrated lane-capacity model.
- Overlapping speed factors use the minimum, rather than multiplying penalties.
  Clearing one event does not remove another event's effects.
- `announceClearance` controls whether travelers receive a clearance estimate.
  The physical scheduler knows event boundaries regardless of traveler knowledge.

IDs must be unique within a Link. Invalid intervals, factors, and lane IDs fail
validation. Links using separate `mesoCapacity` are rejected. MICRO requires
`microEntry.enabled=true`; mobility additionally requires
`htc.mobility.micro-delegated-scheduling=false`. Other vehicle types and MESO
origin-at-end admission are rejected on configured links. Spatial intervals and
lane-specific speed zones require MICRO; MESO retains its aggregate semantics.

## Traversal ownership

`model.disruption.RoadDisruption` supplies the common conditions and progress
calculation. Progress integrates the restriction history from actual entry to the
evaluation tick. A flood from tick 30 through 60 at half speed therefore removes
15 ticks of nominal progress, even if the next completion wake occurs at 100.
Entrance closures do not retroactively delay admitted vehicles.

In mobility's Link-owned path, pending exits are reevaluated before terminal
replies are sent. The Link merges event boundaries with its earliest departure.
Disrupted traversals disable carried rounding and fused downstream-access requests
so their physical timing and journey decision remain explicit.

In hybrid MESO, and mobility's vehicle-owned path, the nominal completion wake
triggers a correlated `CheckDisruptedTraversal` exchange. The Link either confirms
arrival or gives the next evaluation tick. A previous completion wake is not
permission to leave early. Speed factors cannot exceed one, so nominal completion
is an earliest possible check, not a delayed check after an unmodeled speedup.

Vehicles receive local observations when admitted during an event and when an
event starts or ends while they occupy the link. A discovered event remains a
pending decision until the next physically reached link endpoint, even if it
clears before arrival. The configured Person response is reported at discovery;
execution occurs at the endpoint. No event grants a mid-link reversal.
Degraded but passable entry for a Person-owned Car now produces an offer before
occupancy changes. The vehicle waits for its Person's decision. Prohibited entry
is always refused, including after an earlier offer was accepted. Standalone cars
without a Person do not request decision offers; physical admission and closure
checks still apply.

## Decisions before entry

The protocol is: entry request, terminal `LinkEntryOffer`, Person decision, fresh
Node access, and a new entry request carrying consent when appropriate. The Link
does not retain a vehicle's unused Node capacity reservation during the decision.
The original private-vehicle trip stays active: accepting, waiting, and rerouting
do not manufacture an interrupted trip or discard distance already traveled.

The Person compares the current route, a detour excluding the offered link, and
waiting when a clearance estimate was announced. The offer supplies nominal and
degraded traversal times for the current link, computed from the Link's occupancy
snapshot. Remaining roads use lengths divided by the Person's configured
`modeChoiceWeights.avgCarSpeedMs` prior and the scenario clock, with locally learned
conditions applied. These are estimates, not predictions of future congestion or
junction waits. Per-link durations round up to ticks. Graph distance weights are
never interpreted as time: the detour search uses these time costs with a zero
heuristic. Decisions do not acquire global knowledge of disruptions or dynamic
routing costs. Accounted routing performs this calculation in its RoutingService;
other configurations calculate the same deterministic estimates locally.

For `response="Reroute"`, the policy first accepts delay within tolerance. Otherwise
it considers detours meeting the minimum benefit and cooldown, and announced
waiting whose total time beats continuing. It selects the better feasible detour
or announced wait. With unknown clearance and no qualifying detour, it may wait
for bounded reconsideration intervals. At the optional wait budget it enters the
still-passable route. If no complete feasible route is known, it continues
reconsidering rather than treating a blocked route as usable. A required wait for
prohibited passage cannot be overridden by a tolerance or time budget.

Wait budget applies to a continuous decision at one offered link; rerouting or
entering ends that wait. Cooldown for before-entry route changes persists in Person state. Delay
tolerance measures the offered link's extra time; accumulated schedule lateness is
not included yet. No random
choice is used in this increment. `Continue` accepts a feasible current route;
`Wait` uses the bounded wait policy; `ReturnToOrigin` and `SkipActivity` hand off to
the existing plan-change flow at the actual node. A plan change applies once for
the same link and active disruption IDs, so the replacement journey can reconsider
that offer without repeatedly canceling activities or restarting a return trip.

Consent is bound to the vehicle, link, active disruption IDs, speed factor, and
maximum quoted traversal time. Admission rechecks all current restrictions and
the occupancy-based quote. A newly prohibited entry is denied; changed degraded
conditions or a higher quote produce a fresh offer. A cleared restriction permits
ordinary admission. Accepting an offer suppresses a duplicate decision at the
downstream endpoint for those same conditions; a new disruption encountered
inside the link still triggers the existing endpoint response.

Offer state, waits, Person decision memory, and any pending routing/reply obligation
survive checkpoints. Sequence checks reject superseded replies. A stale vehicle
request receives rejection without canceling the Person's unrelated scheduled
activity or walking wake.

## Person decisions

Configure `disruptionPolicy` on Person state:

```json
{
  "disruptionPolicy": {
    "response": "Reroute",
    "reconsiderAfterTicks": 60,
    "acceptableDelayTicks": 30,
    "maximumWaitTicks": 120,
    "minimumRerouteBenefitTicks": 15,
    "rerouteCooldownTicks": 60
  }
}
```

| Response | Current behavior |
| --- | --- |
| `Continue` | Resume toward the current activity. Prohibited entry becomes waiting. |
| `Wait` | Remain at the reached endpoint, then reconsider after the configured interval. |
| `Reroute` | Route toward the current activity, excluding locally learned closed links. |
| `ReturnToOrigin` | Construct travel to the last executed activity location; record canceled future activities. |
| `SkipActivity` | Record the current destination activity as skipped and travel to its successor when available. |

This table describes the existing recovery when a disruption is discovered inside
a link or entry is prohibited. Passable entry offers use the comparisons above.

The positive reconsideration interval and nonnegative thresholds are measured in
simulation ticks. These are deterministic configurable policies, not calibrated utility models.
Mode switching, safe stopping locations, emergency response and activity utility
evaluation are later work. Waiting at an endpoint is a MESO node abstraction; this
implementation does not model parking-space occupancy or a physical U-turn.

The vehicle completes an interrupted segment at its reached node and hands control
to the Person. The replacement uses the same vehicle and its actual location.
Unused Node capacity reservations are returned, and the first road of a recovery
journey requests fresh Node admission. Original plans and executed prefixes remain
available. Partial distance stays accumulated until actual activity arrival;
interruption does not increment completed trips or imply arrival at a remote
activity. `interruptedJourneys` and `skippedActivities` record the changed plan.

If recovery finds no route, the Person waits and retries from the same node instead
of using the legacy vehicle teleport fallback. The simulation horizon bounds this
process. Knowledge of announced clearance expires at the supplied tick; otherwise
closed-link avoidance expires after `reconsiderAfterTicks`. This is an explicit
memory/reconsideration policy, not hidden access to future event clearance.

Route exclusions travel in `RouteQueryData` for accounted routing and are applied
during compact graph edge relaxation. They do not mutate a JVM-global graph or
publish closures to uninformed travelers. Static route caches are bypassed for
queries with exclusions, and replay keys include the exclusion set.

## State and observations

Disruptions, admitted traversal records, pending decisions, Person knowledge,
retry ticks, vehicle reservations, and interrupted journey records are checkpointed
with actor state. Entry denials and traversal checks echo request sequence IDs.
Every traversal check and denied entry receives a terminal response.

Reports use the existing `report()` pipeline:

- `link_disruption_changed`
- `link_disruption_entry_denied`
- `person_disruption_observed`
- `person_journey_interrupted`
- `person_disruption_journey_started`
- `link_entry_offer`
- `person_entry_decision`
- `car_entry_decision`
- `micro_disruption_emergency_braking`
- `lane_change` with reason `disruption_avoidance`

## Boundaries of this increment

Events are configured in the scenario. Dynamic incident creation and sensor-driven
updates, mode-specific restrictions beyond the current Car-only support, mid-link
turnarounds, transport service strikes, and calibrated capacity reductions are not
implemented. Spatial obstacles, braking, and avoidance on MICRO roads are described
below. A `Strike` cause on a road event is only
a label; it does not cancel transit service.

The existing failure/teleport behavior outside disruption recovery is unchanged.
The new path does not globally replace all preexisting Person failure policies.

## Validation and reproduction

The before-entry increment passed **440 selected Scala tests across 75 suites** and
`sbt assembly`. **34 bounded simulator runs passed**: the original seven cases plus
seven offer cases in each model, and baseline/cooldown/unknown-clearance cases with
accounted routing in each model. The same final jar was used throughout. See the
[entry-decision outcome summary](validation/entry-decisions-2026-12-02.json).

The offer scenarios verify accepting within tolerance, choosing a beneficial detour,
waiting for announced clearance, exhausting a bounded unknown-clearance wait,
preventing repeated route changes, refusing admission when passage closes after
acceptance, and applying activity changes only once on repeated offers. Vehicles
preserve their current trip and odometer when accepting, waiting, or rerouting.
Tests also cover re-offering worsened conditions, checkpointed obligations,
independent serialization, invalid requests, and preserving unrelated Person wakes.

The earlier initial increment passed 402 selected Scala tests across 70 suites, including
Person execution, link flow, routing exclusions, snapshot restoration and an
independent cold serializer. `sbt assembly` succeeded.

Fourteen bounded simulator scenarios passed: baseline, entrance closure, slowdown,
whole-link passage blockage, return to origin, activity skipping and no-route
waiting, each in hybrid and mobility. These runs use one JVM, a 2-by-2 grid,
one Person and one Car, a one-second clock, disabled dynamic routing costs, and
the direct conservative runtime. Mobility enables Link-owned exits. This is
functional validation, not empirical calibration or a multi-JVM/Time Warp
execution claim.

Both models changed the first exit from tick 30 to 40 for the slowdown, and to 50
for the passage blockage. Return journeys physically covered the route back.
Activity skipping preserved the 200 m already traveled; depending on the reached
node, the successor required either zero or another 400 m. No-route runs waited
until passage reopened and then completed, without teleportation. See the
[retained outcome summary](validation/disruption-events-2026-12-02.json).

From the engine checkout, with the sibling `htc-scenarios` checkout available:

```bash
sbt assembly
python3 scripts/validate-disruption-events.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.16.0.jar \
  --output-root /tmp/htc-disruption-check
```

Use a fresh output directory. Reports, configurations, commands and an
`outcomes.json` summary are retained there. Use `--namespaces hybrid` or
`--namespaces mobility` to run one model, and `--base-port` to avoid occupied ports.
The command now runs all 28 disabled-cache cases. `--modes` selects cases with a
baseline always included. To reproduce the six accounted-routing checks:

```bash
python3 scripts/validate-disruption-events.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.16.0.jar \
  --output-root /tmp/htc-entry-accounted-check \
  --accounted --modes offer-cooldown offer-unknown
```

## Spatial MICRO disruptions

MICRO adds the following fields to each disruption:

```json
{
  "id": "accident-left-lane",
  "cause": "Accident",
  "beginTick": 15,
  "endTick": 45,
  "closedLanes": [0],
  "fromPositionMeters": 60,
  "toPositionMeters": 80,
  "visibilityDistanceMeters": 150,
  "speedFactor": 1,
  "affectedLanes": []
}
```

Distances are measured from the Link start. The spatial interval is half-open;
`toPositionMeters` defaults to the Link length. `closedLanes` creates solid
obstacles in those lanes; `blockPassage` creates an obstacle in every lane across
the configured interval. `closeEntry` remains a gate for new arrivals and does not
stop occupants. `affectedLanes` selects the lanes for a speed penalty; an empty
list applies the penalty to all lanes. Overlapping penalties take the minimum
factor. A partial lane closure does not automatically impose a speed penalty.

The Link continues to own MICRO lane occupancy and integrate physical motion.
The traveler receives updates and observations, and owns its journey decision.
Frame T integrates (T-1,T]; a disruption beginning at T affects motion after T.
The Link checks active effects at each physical substep. Vehicles whose rear has
already passed the zone continue normally. Upstream vehicles brake toward a
virtual stopped leader at the obstacle start. The virtual leader never enters
occupancy, loading, or exit accounting.

MOBIL and LC2013 configurations permit obstacle avoidance. A deterministic pass
checks adjacent-lane front and rear gaps and braking safety, respects restricted
lanes, and reuses the strategic cooldown. A vehicle cannot move into an overlapping
obstacle. The normal lane-change pass cannot immediately undo avoidance. With
lane changing disabled, the vehicle waits for clearance. On roads with several
lanes, avoidance can proceed through adjacent lanes toward a clear lane.

A hazard that appears beneath a vehicle holds its actual position; it never moves
the vehicle backward. A safe adjacent lane can permit escape. Otherwise the vehicle
waits until clearance. If a newly appearing or late-visible obstacle leaves too
little braking distance, a geometric position clamp prevents penetration and
reports `micro_disruption_emergency_braking` with the actual deceleration. This is
an explicit emergency approximation and may exceed the configured comfortable
braking limit. Speed-only zones instead use bounded braking, including anticipation
when visible; a suddenly activated speed zone can temporarily contain an overspeed
vehicle. No collision, flood-depth, vehicle damage, or physical lateral trajectory
model is introduced.

New arrivals are refused when all lanes are blocked at a common cross-section of
their requested path. Staggered lane closures at separate positions do not imply a
whole-road closure. Entry is revalidated while queued; terminal denial removes the
pending request and returns any Node reservation. Admission chooses a clear
compatible lane when none was explicitly preferred and checks carried boundary
motion against obstacles. An explicit blocked lane can remain queued even when
another lane is open. An initial measured snapshot must be loaded at its declared
tick; use a later disruption onset when initializing vehicles inside a future zone.

Local observations use visibility distance, lane relevance, and the vehicle's
actual front/rear position. The Link checkpoints each vehicle's observed incident
IDs and emits a new observation only when that signature changes, including
clearance. Newly downstream vehicles do not acquire a false observation of an
upstream incident. A discovery retains the existing Person policy: recovery occurs
at the physically reached endpoint, with already traveled distance credited once
and old Link occupancy released. Mid-link reversal and interrupted trips from an
arbitrary point remain future work. Before-entry travel-time offers also support MICRO as described below.

The reproducible physical smoke checks are:

```bash
python3 scripts/validate-micro-disruption-events.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.16.0.jar \
  --output-root /tmp/htc-micro-disruption-check
```

They exercise full blockage, overlapping activation, MOBIL and LC2013 avoidance,
lane-specific slowing, closure while entry is queued, and Person recovery through
a MICRO-to-MESO boundary in
both namespaces. Use a fresh output directory. Detailed outcomes and the jar hash
are retained with each run.

### MICRO validation (2026-12-03)

The selected regression suite passed **574 tests across 88 suites**, followed by a
successful assembly. Native simulator checks passed all seven MICRO cases in both
namespaces: blockage, overlapping activation, MOBIL avoidance, LC2013 avoidance,
lane-specific slowing, queued-entry closure, and Person recovery. Ten additional
MESO baseline, closure, blockage, and entry-offer cases passed during this increment.

The Person scenarios reached the actual endpoint, credited the first 200 m once,
then completed the remaining journey with a total of 400 m and one completed trip.
The overlap scenarios each reported one emergency braking event; the other
physical cases completed without emergency braking. Both mobility integration
cases were rerun after connecting queued-entry revalidation in the final build.

The [retained evidence](validation/micro-disruptions-2026-12-03.json) identifies the
exact jar hash and raw artifacts for each case, the final build, and the startup
deadline retries. The MICRO harness defaults to a 120-second startup/run deadline;
use `--timeout` to override it.

## MICRO decisions before entry

Person-owned Cars use the same terminal offer, decision, fresh Node access, and
new entry request on MICRO roads. An active relevant lane closure or speed zone
can produce an offer even when a usable lane keeps the estimated delay small.
The Person's tolerance, wait budget, reroute benefit, cooldown, and activity-change
policies apply to these offers. A whole-road closure or an incompatible blocked
lane without a bypass is refused before occupancy changes.

`model.disruption.MicroEntryEstimator` estimates only the requested section,
from `initialPosition` to `arrivalPosition` (or the Link end). It partitions that
section at active incident boundaries and considers permitted lanes, adjacent
lane connectivity, the selected entry lane, the actual outgoing lane contract,
and whether lane changing is enabled. Restricted bus, bicycle, and emergency
lanes are excluded for these Car trips. With lane changing disabled, admission
prefers a passable compatible lane when the caller supplied no explicit lane.
An explicit lane preference is retained and can result in refusal.

For each candidate lane path, travel time sums segment length divided by the
vehicle's desired speed, capped by the incident-restricted road speed inside a
speed zone. Unrestricted segments retain the configured driver speed factor.
Overlapping speed penalties take the minimum. The estimate adds departure
acceleration time and the configured strategic cooldown per lane change. It then
adds a pooled queue-discharge penalty: each vehicle ahead in the requested
section contributes `max(0, 1 - velocity / desiredSpeed)`, and each other pending
entry contributes one vehicle. This equivalent queue is multiplied by
`reactionTime + (vehicleLength + minGap) / desiredSpeed`, divided by the minimum
number of open permitted lanes. The nominal comparison removes incident effects
while keeping the same traffic snapshot. Durations round up using the Link
integration period (`microTimeStep * microTicksPerGlobalTick`); configured subsecond
scenarios require this to equal the scenario clock. This also covers legacy MICRO
configurations with a different integration period under the default clock. The reported movement factor compares the two traversal estimates before
the queue penalty, so queue fluctuations do not change the incident signature.

These are deterministic snapshot estimates. They do not predict future gaps,
signal phases, downstream discharge, vehicle arrivals, or incident clearance.
Lane changes have no spatial duration in the estimator; the physical model still
checks actual gaps and can delay a maneuver. The estimate is recomputed at entry
and while queued. Announced clearance remains a separate input to the Person's
comparison of waiting with entering or rerouting.

The consent token records that the offer came from a MICRO snapshot. A fresh
estimate may improve without asking again, provided the actor, Link, active
incident IDs, and accepted tick ceiling still match. A larger estimate or a new
incident produces another terminal offer; prohibited entry produces a terminal
refusal. Any reserved Node slot is returned before the Person decides, and the
pending Link request is removed when that offer or refusal replaces entry. Delayed
queued requests use zero entry velocity and no carried boundary remainder when
being revalidated.

MICRO consent covers later local observations of the incident IDs already
disclosed, including a subset after passing a zone or changing lanes. A new
incident ID still triggers the existing discovery and endpoint-recovery flow.
This prevents an accepted speed zone from manufacturing another interrupted trip
merely because its local speed factor differs from the section-weighted offer.
Tokens and pending decisions remain in checkpointed state and the existing cold
wire protocol. Actual occupancy, movement, distance, and completion still come
from the physical simulation.

To reproduce the native offer scenarios:

```bash
python3 scripts/validate-micro-entry-offers.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.16.0.jar \
  --output-root /tmp/htc-micro-entry-check
```

The scenarios cover entering, rerouting, announced waiting, bounded waiting with
unknown clearance, a new closure after consent, and accepted partial lane closure
with physical avoidance. Use `--accounted --modes reroute wait` to exercise the
RoutingService exchange. Output directories must be fresh; `--base-port`,
`--namespaces`, `--modes`, and `--timeout` control bounded runs.


## HTC 3.16.0 release validation

The final release JAR passed 60 real-simulator cases: 28 MESO journey/entry
cases, 14 physical MICRO cases, 12 MICRO entry decisions, four accounted
RoutingService decisions, and two cross-JVM routing/offer regressions. Both
`hybrid` and `mobility` namespaces are covered. The accounted reroute fixture
uses a 402 m alternative to avoid an equal-distance initial-routing tie; its
physical distance assertion remains exact. Other MICRO entry cases complete
400 m and one trip, without teleportation.

See [release evidence](validation/htc-3.16.0-release-2026-12-03.json) for the
exact JAR hash, final Scala suite result, outcomes and retained artifact paths.

## Measured outcomes (3.16.1)

`person_trip_started` also carries `origin_node` (the node the person leaves from) and
`destination_node` (the node of the Activity the trip leads to). Both are optional: they are
omitted when unknown, notably `destination_node` for a multi-leg trip whose next Activity is not
yet at the head of the plan. They let live viewers draw an origin–destination line from the
start of a trip; they are not a route, and carry no per-link detail. For a leg driven in a
private vehicle the event also carries `vehicle_id` (the vehicle's actor id, the `car_id` of its
`enter_link` events), so a viewer can follow that vehicle's own link events instead of
needing a route.

For legs that are not driven in a private vehicle, `leg_destination_node` is where that leg
ends (the walk's destination, or a transit leg's alighting stop) and a transit leg also carries
`transit_line`. They are known at the start of the leg, unlike `destination_node`, which is
absent when the trip's final Activity is not at the head of the plan. Boarding events report
only passenger counts, not person ids, so a person is not linked to the transit vehicle that
carries them.

`person_trip_started` now carries `disruption_metrics_version=1`. For a run whose
trip starts all carry this marker, absent wait/removal events mean measured zero;
older runs have unavailable outcome measurements.

`disruption_wait_interval` reports actual `begin_tick`, `end_tick`,
`duration_ticks`, `duration_seconds` and `seconds_per_tick`, with Person and
vehicle IDs. Scope `entry` covers an applied Car entry Wait until its actual
resumption; scope `recovery` covers the Person's wait between an interrupted
vehicle journey and its next physical recovery departure. Reconsideration
intervals are recorded separately and do not overlap. Open intervals live in
checkpointed state. Horizon finalization reports only elapsed waiting with
`horizon_truncated=true` and outcome `horizon`; it does not predict clearance or
change model state. Completed intervals have outcome `resumed`.

`disruption_activity_removed` records each actual plan edit with response
`ReturnToOrigin` (canceled activity) or `SkipActivity` (skipped activity). Repeated
entry offers that do not edit the plan produce no extra removal events. These
counts describe executed edits, rather than policy selections or Car mirrors.

Prometheus exposes `htc_disruption_wait_seconds` (histogram labeled by bounded
`scope`/`outcome`) and `htc_disruption_removed_activities_total` (counter by
`response`). As with existing metrics, process counters are separate from audited
committed-run totals; absent series are unavailable.

Schedule completion now credits a completed final leg even when schedule
truncation removed the following Activity. Previously, a terminal walk's trip
metrics were emitted but its distance/trip count were absent from daily totals.
Unfinished walking distance remains uncredited.


The 3.16.1 artifact passed 2,091 Scala tests, 83 final targeted tests and 60 native
simulator checks: 32 MESO, 14 physical MICRO, 12 MICRO entry decisions, and two
additional Person recovery waits censored at the horizon. Both namespaces passed.
The terminal-walk fixture credits exactly 400 m and one trip after truncation;
entry/recovery horizon fixtures report only elapsed waiting (229/227 seconds).
See [retained validation](validation/disruption-outcomes-2026-12-03.json).
To reproduce the new branches, run the MESO harness with
`--modes terminal-walk offer-horizon no-route-horizon` and a fresh output directory.
