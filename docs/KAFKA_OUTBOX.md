# Legacy HTC 3.15.3 outbox recovery

HTC 3.15.4 live output no longer uses this outbox. See [LIVE_OUTPUT.md](LIVE_OUTPUT.md).
The following describes the previous release and the opt-in recovery tool only.

# Durable Kafka output without broker-dependent simulation ticks

Since HTC 3.15.3, `KafkaReportData` writes the existing Kafka wire events into a
local SQLite outbox. It never creates a Kafka producer or waits for Kafka.
`KafkaOutboxRelay` is a separate JVM with its own CPU and memory limits.

Each committed delivery is acknowledged after a SQLite transaction commits with
`synchronous=FULL` and WAL enabled. Partial batches are flushed at a mailbox
boundary, so a receipt does not depend on reports from a future tick. One IO task
per sink performs writes; asynchronous results return to the actor's mailbox.
There is no chain of pending Kafka futures inside the engine.

Both runtime and final timing-report drains wait for local writes only. A stopped
or unavailable broker leaves events on disk and does not prevent simulation
completion. Local disk errors are reported as runtime failures; successful receipts
are never issued for failed local writes. Parquet and ClickHouse retain their
existing contracts.

## Delivery and restart contract

Each sink creates a unique `.sqlite` database under `HTC_KAFKA_OUTBOX_DIR`; the
wire payload still includes its simulation ID, scenario ID, node, entity and tick.
An independent relay reads bounded prefixes, publishes the original topic, entity
key and JSON bytes, then deletes only the broker-acknowledged prefix. It closes
read transactions before waiting on Kafka, allowing the engine to keep appending.
The queue and its small accounting table are updated atomically.

Delivery is **at least once**. A relay interruption after Kafka acknowledges but
before SQLite deletes a batch can repeat that batch. The stable Kafka header
`htc-outbox-id` (`database filename:sequence`) identifies those repeats. Consumers
are not automatically deduplicated. Order is FIFO within each sink's database;
there is no new global ordering across JVMs or runs.

One relay owns an OS file lock per outbox root. Restarting it resumes pending rows
from prior runs as well as current ones. Database files are retained after draining;
freed pages are reused and incremental vacuum reclaims pages. Disk space must
accommodate the backlog while publication is slower than generation. This design
removes broker acknowledgements from the engine path; local output IO still has
to keep pace with the simulation.

## Running

The local, single-node Beluga and four-JVM Beluga Compose stacks include
`kafka-outbox-relay`. It shares the existing `engine_output` volume, with a 512 MiB
Java heap, a 1 GiB container limit and at most two CPUs. Engine workers do not
depend on this service, Redpanda health or the live WebSocket bridge. The native
platform launcher also starts the relay independently of engine API resets.

For standalone JVM launches, run the publisher separately:

```bash
HTC_KAFKA_OUTBOX_DIR=/shared/output/kafka-outbox \
HTC_BUS_KAFKA_BROKERS=localhost:9092 \
java -Xmx512m -cp hyperbolic-time-chamber-3.15.3.jar \
  org.interscity.htc.core.actor.manager.report.KafkaOutboxRelay
```

The engine and relay must resolve their outbox directories to the same persistent
storage. The engine default is `output/kafka-outbox`. Beluga workers use
`/app/hyperbolic-time-chamber/output/kafka-outbox`, while the relay and managed-run
API use `/engine-output/kafka-outbox`, both backed by `engine_output`.

`HTC_KAFKA_OUTBOX_BATCH_SIZE` defaults to 1000 events for local write batching;
partial batches still flush without waiting for that many events. While a disk
commit is active, queued deliveries are coalesced up to this size before the next
commit, including their individual receipts. This avoids one fsync per placement
event during bulk scenario loading. Relay reads use
`HTC_KAFKA_OUTBOX_RELAY_BATCH_EVENTS` (1000) and
`HTC_KAFKA_OUTBOX_RELAY_BATCH_BYTES` (8 MiB). A single larger record is read alone
so it cannot permanently block the queue merely because of the read budget.
Broker message-size limits still apply.

The relay writes `relay-status.json` with `pendingEvents`, `pendingPayloadBytes`,
`publishedEvents`, a timestamp and errors. The published counter is process-local;
pending counters are durable. This status is independent of the simulation's
completed state. A completed run can still have live events awaiting publication.

## Validation

Regression tests cover reopening, transaction rollback, bounded reads, failed
publication/retry, concurrent appends behind an acknowledged prefix, local commit
receipts, final flush with a broker unavailable and explicit disk failure.
The real-engine acceptance check runs ten cars through two MICRO links with the
container network disabled, checks natural completion and closed Parquet output,
then verifies publication from disk by a separate JVM after the engine stops.
Release-specific results are recorded in the platform deployment validation JSON.
