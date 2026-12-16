# Civil participation through physical walking

Both `hybrid` and `mobility` civilians can travel to a protest from their current physical node, occupy its space, return, and resume their saved routine. This applies to people committed to participating at scenario initialization and to people who decide to join during the simulation.

`plannedParticipation: true` declares the initial intention to participate. It schedules departure at the first safe activity boundary at or after `participationTick`, within the evaluation window. It does not place the person at the protest or require an Epstein activation before departure. Once at the site, the configured social behavior resumes; the Epstein equations are unchanged. With `plannedParticipation: false`, the configured behavior decides whether to participate, as before.

The temporary plan is a walking leg, a `civil_participation` activity, a return walking leg, and a `civil_return` activity. The saved routine is then restored according to the existing resume policy. A person already traveling finishes the current leg before changing activities. Route preparation uses `currentPhysicalNodeId`, not the original plan's starting node.

## Physical route and occupancy

Enable physical participation with the per-person `civil.config.spatialWalking` configuration. Without it, existing graph walking remains available.

```json
{
  "enabled": true,
  "behavior": "Epstein",
  "environment": { "id": 900000001 },
  "plannedParticipation": true,
  "participationTick": 0,
  "destinationNodeId": 20,
  "participationDurationTicks": 600,
  "spatialWalking": {
    "topology": {
      "topologyId": "walkway",
      "topologySha256": "<semantic SHA-256 from SpatialTopologyResources>"
    },
    "speedMetersPerSecond": 1.4,
    "linkAliases": [{ "routeLinkId": 2, "physicalLinkId": 1 }],
    "maxSearchCells": 100000
  }
}
```

The native routing graph selects the directed links. A bounded four-neighbor search refines that path into metric waypoints through `Node(origin) → Link → Node → … → Node(destination)`. Straight runs are compressed. Every domain must exist in the shared prepared topology and its actual Node/Link actor must have spatial walking enabled. The mobility model instance must bind the topology resource. Current execution requires one-second ticks and speed at least the grid cell size in meters per second, because domain entry bridges adjacent cells in one tick.

Opposite directed graph links may refer to a single physical road using explicit `linkAliases`. They must not create overlapping physical surfaces with different owners. Missing geometry, disconnected paths and exhausted search budgets reject preparation; they do not substitute a forecast walking timer. The graph path is refined as supplied; there is no search for a different graph route when its physical refinement fails.

Default origin and destination anchors use the person's ID modulo the domain's sorted cells. This distributes endpoints deterministically but does not guarantee distinct cells. An optional `destinationPoint: {"x": ..., "y": ...}` selects the target cell explicitly; arrival is at that cell's center. Scenario preparation should assign distinct target cells when simultaneous stationary participants must fit. Dynamic occupancy is resolved by the existing walking protocol, including waiting for occupied cells.

Arrival starts the participation duration only after the actual physical completion update. The destination Node retains the pedestrian footprint in `Holding` state throughout the activity. A return walk replaces that held state atomically at the same metric position; it does not release and reacquire a cell. On return completion, normal routine activities release the temporary spatial occupancy. Destruction cancels held occupancy. These states survive snapshots.

If the return route cannot be prepared, the person remains at the site with the footprint and saved routine intact and reports `civil_return_unavailable`. Local participation still acquires a Node cell, with zero walking distance. All domain handoffs remain atomic; no pedestrian is physically split across domains.

## Validation

The regression suites cover both namespaces, planned departure, Epstein adhesion, local participation, return without a physical path, and snapshot restoration during site occupancy. Routing tests cover graph-to-grid refinement, reverse aliases, disconnected domains and search budgets.

Validation on 2026-12-15 passed 314 tests in 39 suites, assembly, and four real executions. Each execution measured 6 m outward and 6 m back, with actual site arrival at tick 13, return decision at tick 17, home arrival at tick 30, and completion of the restored routine at tick 110.

Real execution is reproducible with:

```bash
sbt assembly
python3 scripts/validate-civil-spatial-participation.py \
  --jar target/scala-3.3.5/hyperbolic-time-chamber-3.17.3.jar \
  --output-root /tmp/civil-spatial-participation
```

The validator runs planned participation and Epstein adhesion in each namespace with real Civilian, CivilEnvironment, Node and Link actors. It checks physical arrivals, the full participation interval, return to the original node, measured walking distance, all reservation commits/releases, and clean engine completion. Evidence is recorded in [the validation record](validation/civil-spatial-participation-20261215.json).

Travel and stationary physical presence are now complemented by [optional local motion](CIVIL_SPATIAL_SITE_MOTION.md), which preserves the same activity deadline and suspended routine. [Shared spatial perception](CIVIL_SPATIAL_PERCEPTION.md) optionally filters social counts and police targets through confirmed positions. Lemos/HAR social movement policies remain subsequent work.
