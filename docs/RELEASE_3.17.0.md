# v3.17.0 — Configurable civil behavior and mobility coupling

Civilian and Police actors now reuse native Person mobility through shallow
adapters for both `hybrid` and `mobility`. Stable scenario aliases select the
adapter through the configured model namespace. Shared handlers own civil
behavior, while serializable actor state retains decisions, continuations and
pending replies.

## Behavior and integration

- Scheduled participation and Epstein rule A with seeded traits, local
  message-based perception, legitimacy profiles, withdrawal and repeated episodes.
- Mobile police with native plans or walking patrols, configurable action windows,
  vision, target selection, arrest probability and jail durations. The environment
  reserves targets atomically; custody and release preserve native plan state.
- Actual participation-site occupancy drives owned road effects through explicit
  thresholds, hold times, hysteresis, finite leases and monotonic revisions.
  Links explicitly authorize producers; clearing one channel preserves other
  producers and scheduled incidents.
- Cars already inside a dynamic Link are tracked before the first incident.
  Early clearance revises MESO traversal timing instead of waiting for an old
  lease expiry. MICRO uses existing physical disruption and queued-entry behavior.
- The node-local scheduler discards obsolete additive wakes after committed
  actor retirement, releasing worker claim slots without dispatching to stopped
  actors. Exception diagnostics retain the underlying stack trace.

Civil behavior, police actions and dynamic road coupling are disabled by default.
Global HOCON and per-entity JSON expose all behavior and coupling parameters.

## Validation

- Full Scala regression: **2,183 tests in 390 suites passed** (`hybrid` selected).
- Civil/disruption and native link/car regression: **154 tests in 22 suites
  passed with each namespace selected**.
- Scheduler-specific checks: **12 tests in two suites passed**, included in the
  final full regression.
- The release JAR is checked with ten isolated single-node scenarios: coupled
  and uncoupled MESO/MICRO in both namespaces, including both MESO exit owners
  in `mobility`. Retained results include its SHA-256.

See [retained release validation](validation/civil-coupling-3.17.0.json).

## Scope

This is an urban adaptation of Epstein's decision rule. Custody holds a civilian
at the current node; police move through native plans rather than random lattice
movement. These checks do not establish lattice equivalence, urban calibration,
general Time Warp behavior or shard-migration correctness.

Dynamic road effects currently support Cars on full-link MESO without the
separate capacity model, and physical MICRO with queued entry and delegated MICRO
scheduling disabled. Strike/Riot/Demonstration can label configured road effects;
transit-service strikes and a separate labor-participation model are future work.
No deployment or shared-service restart is part of this release.

## Configuration and reproduction

- [Civil model and lifecycle](CIVIL_MODEL.md)
- [Epstein parameters and perception](CIVIL_EPSTEIN.md)
- [Police, custody and road coupling](CIVIL_POLICE_ROADS.md)
- [Example settings](examples/civil/police-road-settings.json)
- [Native validation script](../scripts/validate-civil-coupling.py)
