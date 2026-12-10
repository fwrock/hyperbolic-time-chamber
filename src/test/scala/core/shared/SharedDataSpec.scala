package org.interscity.htc.core.shared

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.{Await, Future, Promise}
import scala.concurrent.duration.*

final case class SharedExamplePayload[A](enabled: Boolean, entries: List[A])

class SharedDataSpec extends AnyFlatSpec with Matchers {
  private val dataKey = SharedKey("example", "status", SharedCodec.json[String]("example.status.v1"))
  private def update(version: Long, payload: Option[String] = Some("\"open\"")): SharedUpdate =
    SharedUpdate("run", dataKey.domain, dataKey.name, dataKey.codec.schemaId, "owner", version, version, payload)

  "shared replicas" should "ignore old and duplicate updates and preserve deletion versions" in {
    val replica = new SharedReplica("run")
    replica(update(2)); replica(update(1)); replica(update(2))
    replica.get(dataKey).get shouldBe SharedValue("open", "owner", 2L, 2L)
    replica(update(3, None)); replica(update(2))
    replica.get(dataKey) shouldBe None
    replica.latest(dataKey.domain, dataKey.name).get.version shouldBe 3L
    replica(update(4, Some("\"closed\"")))
    replica.get(dataKey).get.value shouldBe "closed"
  }

  it should "isolate runs and reject conflicting writers, schemas and reused versions" in {
    val replica = new SharedReplica("run")
    replica(update(1).copy(runId = "other"))
    replica.get(dataKey) shouldBe None
    replica(update(1))
    an[IllegalArgumentException] should be thrownBy replica(update(2).copy(publisherId = "other"))
    an[IllegalArgumentException] should be thrownBy replica(update(2).copy(schemaId = "v2"))
    an[IllegalArgumentException] should be thrownBy replica(update(1, None))
    an[IllegalArgumentException] should be thrownBy replica.get(dataKey.copy(codec = SharedCodec.json[String]("v2")))
  }

  it should "encode arbitrary key components without delimiter collisions" in {
    update(1).copy(domain = "a:b", key = "c").recordKey should not be
      update(1).copy(domain = "a", key = "b:c").recordKey
  }

  it should "preserve parameterized payload types and nested case classes through JSON" in {
    val codec = SharedCodec.json[Map[String, List[SharedExamplePayload[Int]]]]("example.payload.v1")
    val payload = Map("values" -> List(SharedExamplePayload(true, List(1, 2, 3))))
    codec.decode(codec.encode(payload)) shouldBe payload
    codec.decode(codec.encode(payload))("values").head.entries.head shouldBe 1
  }

  private class Transport extends SharedTransport {
    var receive: SharedUpdate => Unit = _
    var ready: () => Unit = _
    var failed: Throwable => Unit = _
    var accepted = true
    val delivered = Promise[Unit]()
    var closed = false
    def start(r: SharedUpdate => Unit, ok: () => Unit, failure: Throwable => Unit): Unit = {
      receive = r; ready = ok; failed = failure
    }
    def offer(update: SharedUpdate): Option[Future[Unit]] = Option.when(accepted)(delivered.future)
    def close(): Unit = { closed = true; delivered.tryFailure(new IllegalStateException("closed")) }
  }

  "shared sessions" should "gate reads and writes until readiness and distinguish admission from delivery" in {
    val transport = new Transport
    val session = new SharedSession("run", transport, 1024)
    session.start(() => (), _ => ())
    an[IllegalArgumentException] should be thrownBy session.get(dataKey)
    Await.ready(session.publish(dataKey, "open", "owner", 1, 0), 1.second).value.get.isFailure shouldBe true
    transport.ready()
    val published = session.publish(dataKey, "open", "owner", 1, 0)
    published.isCompleted shouldBe false
    session.get(dataKey).get.value shouldBe "open"
    transport.delivered.success(())
    Await.result(published, 1.second) shouldBe ()
  }

  it should "reject full queues, oversized values and stale publications without changing the replica" in {
    val transport = new Transport
    val session = new SharedSession("run", transport, 32)
    session.start(() => (), _ => ()); transport.ready()
    transport.accepted = false
    Await.ready(session.publish(dataKey, "open", "owner", 1, 0), 1.second).value.get.isFailure shouldBe true
    session.get(dataKey) shouldBe None
    transport.accepted = true
    session.publish(dataKey, "open", "owner", 2, 0)
    Await.ready(session.publish(dataKey, "stale", "owner", 1, 0), 1.second).value.get.isFailure shouldBe true
    Await.ready(session.publish(dataKey, "x" * 100, "owner", 3, 0), 1.second).value.get.isFailure shouldBe true
    session.get(dataKey).get.value shouldBe "open"
    session.close()
  }

  it should "replicate removals and invalidate retained handles on shutdown or failure" in {
    val transport = new Transport
    val session = new SharedSession("run", transport, 1024)
    var failure: Option[Throwable] = None
    session.start(() => (), e => failure = Some(e)); transport.ready()
    transport.receive(update(1))
    session.get(dataKey).get.value shouldBe "open"
    session.remove(dataKey, "owner", 2, 1)
    transport.receive(update(1))
    session.get(dataKey) shouldBe None
    transport.failed(new IllegalStateException("broker failed"))
    failure should not be empty
    transport.closed shouldBe true
    an[IllegalArgumentException] should be thrownBy session.get(dataKey)
    Await.ready(session.publish(dataKey, "closed", "owner", 3, 2), 1.second).value.get.isFailure shouldBe true
  }
}
