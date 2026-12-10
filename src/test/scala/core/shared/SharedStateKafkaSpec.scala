package org.interscity.htc.core.shared

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.cluster.{Cluster, MemberStatus}
import org.apache.pekko.testkit.TestProbe
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import scala.concurrent.Await
import scala.concurrent.duration.*

/** Opt-in real-broker test: HTC_SHARED_STATE_TEST_BROKERS=localhost:19092. */
class SharedStateKafkaSpec extends AnyFlatSpec with Matchers {
  "shared data over Kafka" should "replicate across nodes, replay retained values and tombstones, and close every session" in {
    val brokers = sys.env.getOrElse("HTC_SHARED_STATE_TEST_BROKERS", cancel("real Kafka broker not configured"))
    val topic = s"htc.shared-test.${UUID.randomUUID()}"
    val config = ConfigFactory.parseString(s"""
      pekko.actor.provider = cluster
      pekko.actor.fail-mixed-versions = off
      pekko.remote.artery.canonical.hostname = "127.0.0.1"
      pekko.remote.artery.canonical.port = 0
      pekko.cluster.seed-nodes = []
      pekko.cluster.jmx.multi-mbeans-in-same-jvm = on
      pekko.loglevel = WARNING
      htc.shared-state.enabled = true
      htc.shared-state.bootstrap-servers = "$brokers"
      htc.shared-state.topic = "$topic"
      htc.shared-state.partitions = 2
    """).withFallback(ConfigFactory.load())
    val first = ActorSystem("sharedKafkaTest", config)
    val second = ActorSystem("sharedKafkaTest", config)
    var replay: Option[SharedSession] = None
    try {
      val a = SharedState(first); val b = SharedState(second)
      a.node; b.node
      Cluster(first).join(Cluster(first).selfAddress)
      Cluster(second).join(Cluster(first).selfAddress)
      val observer = TestProbe()(first)
      observer.awaitAssert(Cluster(first).state.members.count(_.status == MemberStatus.Up) shouldBe 2, 20.seconds)
      val runId = UUID.randomUUID().toString
      val nodes = Set(Cluster(first).selfAddress, Cluster(second).selfAddress)
      val coordinator = first.actorOf(SharedStateCoordinator.props(runId, nodes, observer.ref))
      observer.expectMsg(30.seconds, SharedStateCoordinator.Prepared(runId))
      val key = SharedKey("example", "status", SharedCodec.json[String]("example.status.v1"))
      val session = a.current
      Await.result(session.publish(key, "open", "owner", 1, 10), 10.seconds)
      observer.awaitAssert(b.current.get(key).get shouldBe SharedValue("open", "owner", 1L, 10L), 10.seconds)
      // Exercise more than one producer batch, including independent Kafka partitions.
      val publications = (1 to 300).map { i =>
        session.publish(key.copy(name = s"key-$i"), s"value-$i", "owner", 1, 11)
      }
      publications.foreach(p => Await.result(p, 10.seconds))
      observer.awaitAssert((1 to 300).foreach { i =>
        b.current.get(key.copy(name = s"key-$i")).get.value shouldBe s"value-$i"
      }, 10.seconds)
      Await.result(session.remove(key, "owner", 2, 12), 10.seconds)
      observer.awaitAssert(b.current.get(key) shouldBe None, 10.seconds)

      val settings = SharedSettings.from(config)
      val replayed = new SharedSession(runId, KafkaSharedTransport(settings), settings.maxValueBytes)
      replay = Some(replayed)
      val ready = new CountDownLatch(1)
      val failure = new java.util.concurrent.atomic.AtomicReference[Throwable]()
      replayed.start(() => ready.countDown(), e => { failure.set(e); ready.countDown() })
      ready.await(30, TimeUnit.SECONDS) shouldBe true
      failure.get() shouldBe null
      replayed.get(key) shouldBe None
      replayed.get(key.copy(name = "key-300")).get.value shouldBe "value-300"
      // Another execution must not inherit retained records from this one.
      val empty = new SharedSession("another-run", KafkaSharedTransport(settings), settings.maxValueBytes)
      try {
        val emptyReady = new CountDownLatch(1)
        empty.start(() => emptyReady.countDown(), e => { failure.set(e); emptyReady.countDown() })
        emptyReady.await(30, TimeUnit.SECONDS) shouldBe true
        failure.get() shouldBe null
        empty.get(key.copy(name = "key-300")) shouldBe None
      } finally empty.close()

      first.stop(coordinator)
      observer.awaitAssert(intercept[IllegalStateException](a.current), 10.seconds)
      observer.awaitAssert(intercept[IllegalStateException](b.current), 10.seconds)
      an[IllegalArgumentException] should be thrownBy session.get(key)
    } finally {
      replay.foreach(_.close())
      Await.ready(first.terminate(), 20.seconds)
      Await.ready(second.terminate(), 20.seconds)
    }
  }
}
