# Shared data during a simulation

`core.shared` provides a generic, eventually consistent key/value replica per
`ActorSystem`. Values are JSON, with a codec and a versioned schema identifier
chosen by the caller. The core has no dependency on a simulation model.

## Enable and prepare

Set `HTC_SHARED_STATE_ENABLED=true` on every participating JVM. Broker addresses
default to `htc.kafka.bootstrap.servers`; override them with
`HTC_SHARED_STATE_KAFKA_BROKERS`. The topic defaults to
`<environment-prefix>.htc.core.shared-state.v1`, with an optional
`HTC_SHARED_STATE_TOPIC` override. These are process startup settings. The service
is disabled by default and adds no Kafka dependency to existing simulations.

After the cluster quorum is reached, `SimulationManager` freezes the set of Up
members and creates a fresh UUID for this execution. Each member starts its local
consumer, reads every partition and replays retained records. Only after every
member acknowledges readiness does the manager start loading actors. Actor
initialization, warmup and the first tick therefore see an available service.
This handshake makes the service ready; model data prerequisites remain the
responsibility of scenario preparation and warmup.

Each node manually assigns every topic partition. Nodes do not share a consumer
group that would divide records among them. This initial version uses a fixed
startup cohort and fixed topic partitions; adding nodes or expanding partitions
during a run is not supported. Topic-name or partition-count mismatches reject
preparation. A failed replica or delivery fails the simulation
rather than allowing an unnoticed, permanently stale replica.

## Typed API

```scala
import org.interscity.htc.core.shared.*

val statusKey = SharedKey(
  domain = "example",
  name = "availability",
  codec = SharedCodec.json[String]("example.availability.v1")
)
val session = SharedState(context.system).current

val delivered = session.publish(
  statusKey, "available", publisherId = "owner-1", version = 1L,
  simulationTick = currentTick
)
val observed: Option[SharedValue[String]] = session.get(statusKey)
val removed = session.remove(
  statusKey, publisherId = "owner-1", version = 2L,
  simulationTick = currentTick
)
```

`SharedCodec.json[A]` also supports Scala case classes and parameterized
collections. Callers must agree on the codec for a schema identifier; there is no
dynamic class loading from received data. Use a new schema identifier when a
payload's contract changes. A key cannot change its schema within an execution.

`publish` and `remove` return a `Future[Unit]` completed when Kafka acknowledges
delivery. Completion does not mean every replica has consumed the update. A
successfully queued write is immediately visible on the publishing node; other
nodes observe it asynchronously. Queue rejection returns a failed future and
leaves the local value unchanged. Actors must handle rejection without blocking;
when an acknowledgement affects actor state, use `pipeTo(self)` and handle the
message. Never use `Await` inside an actor or hold a spontaneous event open merely
to wait for background replication.

## Ownership, ordering and lifetime

- Keys are identified by `(execution UUID, domain, name)`. Domain, name, schema
  and publisher identifiers are nonempty strings of at most 256 characters. Publishers supply a positive,
  strictly increasing version per key and a nonnegative simulation tick.
- One logical publisher owns a key for the whole run, including after removal.
  Conflicting publishers, schemas or different contents at the same version are
  errors. A replica ignores old versions and identical duplicate messages.
- A removal is a versioned JSON envelope with an absent payload. It remains in
  the replica and compacted topic as a deletion marker so old messages cannot
  resurrect the value. `get` returns `None` for a removed or unknown key.
- Retention, queue capacity and the maximum encoded value size are configured in
  `config/shared-state.conf`. Replay is limited to records retained by the broker;
  this is not durable simulation checkpoint recovery. Existing topic settings
  are not rewritten when another node starts.
- Stopping the simulation coordinator, losing its node, or shutting down the
  actor system closes the local session and clears its replica. Queued/in-flight
  writes that have not completed fail explicitly. Retained handles cannot read
  or write a later run. Kafka records remain subject to topic retention.
- `simulationTick` is metadata, not a visibility barrier. Reads are not integrated
  with Lamport ordering, rollback journals or GVT. This API does not provide
  deterministic, same-tick visibility for consistency-critical simulation state.

The routing cache remains independent; this change does not migrate dynamic
weights or publish any model-specific information automatically.

The [ChangeManager](CHANGE_MANAGER.md) defines immediate changes without
pausing ticks and optional scheduled changes coordinated with the Time Manager.
Its initial scope is conservative execution; the deferred Time Warp requirements
are recorded in that design.

## Validation

Pure tests cover ordering, ownership, schema mismatch, tombstones, isolation,
queue rejection and session invalidation. Lifecycle tests cover the readiness
reply, owner loss and the actual Jackson CBOR control-message binding.

The opt-in integration test starts two Pekko cluster members and uses a real
Kafka-compatible broker. It covers the startup barrier, more than one producer
batch, replication, retained-data replay, removals, run isolation and shutdown:

```bash
HTC_SHARED_STATE_TEST_BROKERS=127.0.0.1:19092 \
  sbt 'testOnly org.interscity.htc.core.shared.*'
```
