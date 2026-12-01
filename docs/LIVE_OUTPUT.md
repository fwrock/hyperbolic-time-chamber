# Real-time visualization and authoritative results

HTC 3.15.4 makes live output best effort. Parquet is the authoritative output and
replay source. Live events are not retained for replay and do not participate in
tick completion, registration, migration or final reporter drains.

Model actors admit live snapshots directly to one bounded in-memory publisher per
JVM. This bypasses actor mailboxes as well as runtime delivery receipts.
A wall-clock admission cap (10000 updates/s per JVM) skips excess updates before
JSON snapshot serialization; it does not pace simulation time. The queue
is capped at 1024 records / 4 MiB by default. Overload evicts old frames; lock
contention or oversized frames drops the current update. Frames older than 200 ms
are discarded before publication. Kafka producer metadata lookup, send and close
run on a dedicated daemon thread, with a separate 4 MiB producer buffer, acks=0,
no retries or idempotence, a 25 ms max-block interval and no shutdown flush.
Broker failures and malformed live payloads never become simulation failures.
Snapshot serialization still costs CPU; transport work and durable commits do not
hold a simulation tick. Time Warp only exposes committed frames after GVT.

`htc-bus-live` starts each bridge with a fresh consumer group at the current tail.
Its wall-clock freshness limit defaults to 2 s (`HTC_BUS_LIVE_MAX_FRAME_AGE`). Each
WebSocket client has a 64-frame drop-oldest buffer, so one slow viewer cannot hold
the shared live tail. Stale frames are discarded at consumption and client output.
The existing JSON envelope, topics, entity keys and simulation IDs are retained;
`realTimeMs` is also carried to the browser. The live viewers follow the latest
received tick directly and no longer expose a playback clock, speed or scrubber.
Their segment history is a short rendering window; timeline controls remain in
the Parquet replay viewer. Kafka/TCP remains the transport; this
is not an implementation of UDP or guaranteed frame delivery.

Configure engine bounds with `HTC_LIVE_QUEUE_CAPACITY`, `HTC_LIVE_QUEUE_BYTES` and
`HTC_LIVE_MAX_AGE`, plus `HTC_LIVE_MAX_EVENTS_PER_SECOND` for snapshot work. For batch runs, omit `kafka` from enabled report strategies to
avoid live snapshot work entirely. Parquet buffering, row groups, compression and
acknowledged final close/flush are unchanged; no SQLite path is touched by live
reporting. Durable output failures remain explicit simulation failures.

The legacy Kafka routing-cost cache also publishes via a bounded background queue
and serves route reads from local memory, falling back to static weights when no
local cost exists. Accounted RoutingService messages remain simulation protocol;
they are not dropped. Existing replay-safety restrictions on external dynamic
weights remain in force.

Old 3.15.3 SQLite queues can still be recovered explicitly with Compose profile
`legacy-kafka-outbox` and `KafkaOutboxRelay`. The profile is not started normally;
the native launcher no longer starts a relay. Old result data is not deleted.

When upgrading an existing 3.15.3 deployment, explicitly stop its old
`kafka-outbox-relay` service before starting the new workers and bridge. Merely
putting a service behind a profile does not stop an already running container.
Keep named volumes and Parquet output; no historic files need to be deleted.

## 3.15.5 loop preparation

The next conservative JSON input window can prepare one bounded chunk per source
while the current window runs. Preparation only reads raw input: filtering, actor
creation and runtime enrollment still happen after the coordinator requests the
window at its safe frontier. Up to ten sources prepare concurrently, with 128
retained records per source by default. `HTC_PROGRESSIVE_PREFETCH_ENABLED=false`
disables preparation; `HTC_PROGRESSIVE_PREFETCH_CHUNK_SIZE` accepts 1 through 500.
Only the first chunk is prepared, so source scanning and actor initialization can
still require a pause. SQLite sources continue using their indexed range reads.
The active conservative scheduler now records progressive blocked wait durations;
earlier zero values from that scheduler did not establish absence of waiting.

Vehicle link flow targets Parquet by default, independently of generic report
selection. Platform launchers no longer enable the engine ClickHouse reporter.
ClickHouse remains available for platform observability. Legacy engine flow export
can be selected explicitly with `HTC_REPORT_LINK_FLOW_STRATEGY=clickhouse` and an
enabled ClickHouse report strategy; its HTTP write queue remains a legacy path,
not the default execution path.

MICRO summaries retain deterministic ID ordering and physical fields while avoiding
temporary per-vehicle collections. Parquet reuses its synchronous Avro row encoder
and measures each batch under `operation="parquet_batch_write"`; batch size,
compression, schema and acknowledged final close/flush retain their contracts.
Preparation counters are `htc_progressive_prepared_records_total` and
`htc_progressive_prepared_chunks_used_total`.

Aggregation equivalence means the same values for the same model state. Concurrent
entries and exits within a tick can still change which intermediate state a summary
or `vehicleCountOnLink` observes. Repeated runs with preparation disabled also show
this variation. The integration comparison checks trajectories, trips, flow
transitions and summary coverage separately and records instantaneous differences;
it does not claim that every report row is identical across executions.
