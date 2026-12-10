package org.interscity.htc.core.change

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ActorRef, ActorSystem, Props}
import org.apache.pekko.cluster.{Cluster, MemberStatus}
import org.apache.pekko.testkit.TestProbe
import org.interscity.htc.core.shared.SharedCodec
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Await
import scala.concurrent.duration.*

class ChangeClusterSpec extends AnyFlatSpec with Matchers {
  import ChangeWire.*
  private def cluster(failCommit: Boolean)(body: (ActorSystem, ActorSystem, ActorRef, String, TestProbe) => Unit): Unit = {
    val config = ConfigFactory.parseString("""
      pekko.remote.artery.canonical.hostname="127.0.0.1"
      pekko.remote.artery.canonical.port=0
      pekko.cluster.seed-nodes=[]
      pekko.cluster.jmx.multi-mbeans-in-same-jvm=on
      pekko.actor.fail-mixed-versions=off
      pekko.loglevel=WARNING
    """).withFallback(ConfigFactory.load())
    val first = ActorSystem("ChangeClusterSpec", config)
    val second = ActorSystem("ChangeClusterSpec", config)
    try {
      ChangeRuntime(first).node
      if (failCommit) second.actorOf(Props(new ChangeNode(ChangeRuntime(second)) {
        override def receive: Receive = {
          case Commit(revision, _) => sender() ! Committed(revision, Some("injected application failure"))
          case event => super.receive(event)
        }
      }), ChangeRuntime.NodeName)
      else ChangeRuntime(second).node
      Cluster(first).join(Cluster(first).selfAddress)
      Cluster(second).join(Cluster(first).selfAddress)
      val simulation = TestProbe()(first)
      simulation.awaitAssert(Cluster(first).state.members.count(_.status == MemberStatus.Up) shouldBe 2, 20.seconds)
      val run = java.util.UUID.randomUUID().toString
      val manager = first.actorOf(ChangeManager.props(run, Vector(ChangeFixtures.model),
        Set(Cluster(first).selfAddress, Cluster(second).selfAddress), simulation.ref, false))
      simulation.expectMsg(20.seconds, ChangeManager.Prepared(run))
      body(first, second, manager, run, simulation)
      val monitor = TestProbe()(first); monitor.watch(manager); first.stop(manager); monitor.expectTerminated(manager)
      monitor.awaitAssert(intercept[IllegalStateException](ChangeRuntime(first).current))
      monitor.awaitAssert(intercept[IllegalStateException](ChangeRuntime(second).current))
    } finally {
      Await.ready(first.terminate(), 20.seconds)
      Await.ready(second.terminate(), 20.seconds)
    }
  }

  "distributed changes" should "seed both nodes, accept a remote client and acknowledge every installed snapshot" in cluster(false) { (first, second, manager, run, _) =>
    val client = TestProbe()(second)
    val retained = ChangeRuntime(second).current
    val old = retained.parameters("test")
    client.send(manager, ChangeRequest(run, "remote", "test", """{"value":13}"""))
    client.expectMsg(Accepted("remote", None, run))
    val result = client.expectMsgType[Applied]
    List(first, second).foreach { system =>
      val snapshot = ChangeRuntime(system).current.parameters("test")
      snapshot.get("value", SharedCodec.json[Int]("int.v1")) shouldBe 13
      snapshot.revision shouldBe result.revision
    }
    old.get("value", SharedCodec.json[Int]("int.v1")) shouldBe 1
    client.send(manager, GetStatus(run, "remote")); client.expectMsg(result)
    client.send(manager, GetStatus(run, "missing")); client.expectMsg(Unknown(run, "missing"))
  }

  it should "fail the execution after a participant rejects commit rather than report success" in cluster(true) { (_, _, manager, run, simulation) =>
    val client = TestProbe()(simulation.system)
    client.send(manager, ChangeRequest(run, "partial", "test", """{"value":13}"""))
    client.expectMsgType[Accepted]
    client.expectMsgType[Rejected].reason should include("injected application failure")
    simulation.expectMsgType[ChangeManager.Failed].reason should include("injected application failure")
    client.expectNoMessage(100.millis)
  }
}
