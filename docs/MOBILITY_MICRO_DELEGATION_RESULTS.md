# Mobility MICRO delegation — implementation and engineering checks

2026-11-25. Branch `feat/mobility-infra-scheduling`; changes remain in the working tree.

## Activation and scope

```bash
HTC_MODEL_NAMESPACE=mobility
HTC_CONSERVATIVE_TRANSPORT=direct
HTC_MOBILITY_MICRO_DELEGATED_SCHEDULING=true
```

The engine default is **off**. HOCON: `htc.mobility.micro-delegated-scheduling`.
Car, Bus, Bicycle and Motorcycle support the handshake. Time Warp and the reference
conservative transport do not negotiate it. MICRO and MESO access contexts are
separate: enabling MICRO delegation does not enable a disabled MESO optimization.

MICRO already has a Link-owned physics clock, so no exit tick is guessed and no
redundant `DelegatedWake` is introduced. The change delegates the boundary exchange
and removes vehicle polling:

1. `EnterLinkData` offers MICRO delegation and its own optional Node-access context.
   Physical admission stores the traversal contract and acknowledges it in
   `MicroEnterLinkData`. Queued admission retains the original request identity.
2. The Link continues running the existing physics strategy and sending the same
   kinematic updates. Delegated vehicles do not schedule polling wakes. Bus stop
   probes remain on the existing update/exit paths.
3. At the physical exit the Link asks the Node in the vehicle's name, echoing the
   vehicle's entry sequence. Car crossing-lane information comes from the actual
   exit, after lane changes, rather than from entry-time state.
4. The first Node answer is combined with `MicroLeaveLinkData`, including Red and
   Full answers. A non-retained immediate grant, or a terminal non-retained road,
   lets the Link perform the usual occupancy/capacity accounting itself.
5. Full answers retain the existing capacity wait. Later grants pass through the
   existing Link-to-vehicle forwarding path, preserving reply identity and ordering.
6. Retained spillback footprints are never released at a mere capacity grant:
   downstream physical admission still triggers their release.

All pending traversal/reply obligations live in `LinkState`; no ActorRefs or new
actor-local reply variables were added. JSON restoration and all four vehicles'
state-interning copies preserve the delegation/cleanup flags. Cleanup uses the
normal report and capacity-freed paths, including MICRO traversal accounting.

The fractional-clock source whitelist previously hardcoded `hybrid.actor.*` and
rejected mobility before startup. `SimulationClock` now asks `ModelBindings` for
the supported classes. Both models retain the same Car/Link/Node/TrafficSignal
restriction; fractional Bus/Bicycle/Motorcycle support was not added.

## Automated tests

```bash
sbt 'testOnly *model.mobility* *core.util.SimulationClockSpec *core.modelbinding.*' assembly
```

648 tests passed, 117 suites; assembly succeeded. A further 14 focused
node-local/runtime/codec tests passed after the startup-order correction below. Coverage includes negotiation,
sequence refresh/stale replies, Full/Red branches, later-grant forwarding,
retained and terminal exits, JSON state restoration, vehicle continuation,
state-interning preservation, and fractional-clock namespace validation.

## Scheduler bootstrap ordering correction

A final four-JVM run failed during loading, before MICRO traversal, with
`wrong node-local epoch`. A peer's `PartitionCohort` can arrive before the local
`ConservativeMembership`: the messages have different senders and therefore no
shared sender-FIFO guarantee. `NodeLocalTimeManager` now buffers early cohorts
with their original sender, then validates their epoch, membership and worker
references once the coordinator's membership arrives. Existing readiness gating
still requires every cohort. There is no timeout, retry or new simulation barrier.

Two deterministic tests force delivery before membership. A valid cohort reaches
readiness; an obsolete epoch still fails the run. The failed startup log is retained
as `final-four-node-micro.log`; confirmations use fresh project/volume names.

An existing single-LP `DelegatedSchedulingCrossOwnerSpec` timed out once in a
combined scheduler-test invocation. Its three cases passed in isolation; that
separate DirectConservative protocol was not modified. This intermittent test
failure has not been diagnosed and is retained in the test logs.

## Simulator checks

Artifacts and complete logs: `/tmp/htc-micro-delegation-validation/`.
Harness: `/tmp/htc-micro-delegation-smoke.py`. Runs use the assembled working-tree
JAR mounted into the previously built Java 25 engine image, with a local Redpanda
broker. No remote Beluga deployment was performed.

The initial matrix ran two off controls and one on run per scenario/backend.
Generated grids use generator seed 11 (runtime seed 42), unchanged inputs across
arms. All clocks and physics inputs are fixed within a comparison. Measurements
are counters, not wall-time or CPU performance claims.

| Case | Off messages (two runs) | On messages | Traversals | Completed trips |
|---|---:|---:|---:|---:|
| 4x4, 40 cars, all MICRO, node-local, one JVM | 5443 / 5443 | 5233 | 210 MICRO | 80 / 80 |
| Same input, four JVMs | 5443 / 5443 | 5233 | 210 MICRO | 80 / 80 |
| Same input, cluster-pool with four TMs | 5443 / 5443 | 5233 | 210 MICRO | 80 / 80 |
| 4x4, 20 cars + 20 bicycles + one bus line, 50% MICRO | 75144 / 75142 | 73158 | 1989 MESO + 1984 MICRO | 80 person trips |
| Retained spillback, 0.1-second clock, capacity-one bottleneck | 7287 / 7287 | 7294 | 24 MICRO | 8 / 8 |

For the car-only cases the 210-message reduction is exactly the eliminated vehicle
cleanup messages (3.86%). All compared trip and physical link-event rows match
exactly, including the four-JVM and cluster-pool cases. Link-summary snapshots
(`sumo_summary_step`) vary between identical off runs as well as between off/on.
Execution timing, actor placement and intentionally changed vehicle message-count
reports are excluded from physical-content comparisons.

The mixed case preserves event counts, all 80 person trips, bus stop-load counts,
and traversal totals. Some individual rows differ: off/off versus off/on differences
are 28 versus 24 for `sumo_tripinfo`, and 2 versus 2 for `leave_micro_link`. This is
an engineering control comparison, not a statistical equivalence claim from two
baseline samples. Link-summary differences are also larger than zero in both.
TM finish operations fall from 117810 / 117809 to 70643, mainly from removing the
Bus MICRO polling loop. CPU and wall-time improvement were not established.

A compatibility run with all five MESO flags plus MICRO delegation enabled also
finished with 80 person trips, 1984 MICRO traversals and 1989 MESO traversals.
It sends 65825 messages. This is a compatibility/completion check, not an assertion
of full report equivalence: MESO-owned exits defer entry-report emission and can
leave one final entry report pending at the horizon. The cyclic bus makes the
mixed runs finish with the expected `horizon-truncated` status.

## Retained spillback acceptance

The existing frozen `micro_spillback_protocol_v1.json`, SHA256
`43dba1baf951e7cbd0f58f2f9a21fcc9e2e0151b4f519ca8921bef2b62685b6e`, is unchanged.
The development case was generated into a fresh directory, with only namespace
and container-path adaptation, and the frozen `discrete-event.json` selected as
the active configuration. Its 0.1-second clock, signal, capacity, driver inputs and
acceptance checks were not tuned.

Both controls and the delegated run pass all 20 checks of the existing inspector:
8 completed journeys; 7 blocked vehicles; 592 wait samples; 6378 physical samples;
minimum gap 2.0000000000001137 m; bottleneck maximum occupancy 1; no missing active
or blocked samples; signal clearance, delayed admission, momentum and no outlet
dwell all preserved. All physical records match exactly, including 5754
`micro_update` rows. Only link-summary rows differ.

Retained traffic does not eliminate its required cleanup. The seven delayed grants
add seven forwarding messages (0.10%) while TM finish operations fall 2367 -> 2351.
This flow therefore does not guarantee fewer domain messages in every regime.

## Final assembled-JAR confirmation

After the bootstrap correction, six further runs completed: a fresh MICRO-off
control, two four-JVM MICRO-on runs, retained spillback, mixed MICRO-on, and mixed
with MICRO-on plus MESO link-owned traversal only. Both four-JVM runs preserve all
80 trips and all physical/trip rows against the control; only link-summary
snapshots differ. The final spillback run again passes all 20 frozen checks and
preserves all physical rows and 8 journeys.

Both final mixed runs complete all 80 person trips, 1984 MICRO traversals and
1989 MESO traversals, with 1881 bus stop-load events. Individual mixed rows vary;
the final MICRO-only run also differs on some MESO/person rows, so this establishes
completion and counter preservation, not exact physical equivalence for mixed
traffic. The partial-flag run has the expected MESO-owned deferred entry reporting
(one final entry pending at the horizon). Its Node-request counters remain
Car=30, Bicycle=32, Bus=1881 and Link=1950, identical to MICRO-only: enabling
link-owned MESO traversal does not accidentally enable Link-owned MESO access.

Final JAR SHA256:
`dde3d36793112f136e16f49942e41cec6552e3257826d40f5f3a9427c5ed304f`.
Final counters: `CONFIRMATION_RESULTS.json` in the validation directory. Comparison
logs and `confirmed-spillback-acceptance.json` are retained alongside it.

## Remaining limits

- These are bounded engineering/differential checks, not new SUMO/MATSim or empirical validation.
- Motorcycle uses the common implementation and has handler/state-restoration tests;
  generated mode-choice scenarios still do not put motorcycles on the road.
- The reserved spillback cases and fractional-clock multi-host runs were not run.
- The earlier `beluga-mobility-2026.11.25-9d5fc73` archive remains the MESO-only release.
  Updated deployment sources enable MICRO in `flags-on.env` for the next image build.
- No commits, pushes or PR updates were made.
