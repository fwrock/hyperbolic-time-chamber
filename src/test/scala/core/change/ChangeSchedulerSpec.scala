package org.interscity.htc.core.change

import com.typesafe.config.ConfigFactory
import io.prometheus.client.CollectorRegistry
import org.apache.pekko.actor.{ActorRef, ActorSystem, Props}
import org.apache.pekko.testkit.TestProbe
import org.htc.protobuf.core.entity.event.control.execution.StartSimulationTimeEvent
import org.interscity.htc.core.actor.manager.time.ChannelClosedGlobalTimeManager
import org.interscity.htc.core.metrics.core.SimulationMetricSet
import org.interscity.htc.core.runtime.EventOrder
import org.interscity.htc.core.runtime.accounting.{JoinRuntimeManager, RuntimeFailure}
import org.interscity.htc.core.runtime.conservative.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Await
import scala.concurrent.duration.*

class ChangeSchedulerSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  import ChangeWire.*
  private implicit val system: ActorSystem = ActorSystem("ChangeSchedulerSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { Await.ready(system.terminate(), 10.seconds); () }
  private class Global(simulation: ActorRef, sink: ActorRef) extends ChannelClosedGlobalTimeManager(100, false, simulation) {
    override protected lazy val directInteractions = false
    override protected lazy val nodeLocalScheduling = false
    override protected def expectedWorkers = 1
    override protected def simulationMetrics = metrics
    private lazy val metrics = new SimulationMetricSet(new CollectorRegistry())
    override protected lazy val reportManagerRef = sink
    override def onStart(): Unit = ()
  }

  "conservative changes" should "wait for in-flight work, introduce a missing tick and hold model work until confirmation" in {
    val simulation = TestProbe(); val worker = TestProbe(); val change = TestProbe()
    val global = system.actorOf(Props(new Global(simulation.ref, TestProbe().ref)))
    worker.send(global, JoinRuntimeManager(worker.ref)); worker.expectMsgType[ConservativeMembership]
    change.send(global, BindScheduler("run")); change.expectMsg(SchedulerBound("run"))
    simulation.send(global, StartSimulationTimeEvent(startTick = 0))
    val first = worker.expectMsgType[CollectConservativeReady]
    worker.send(global, ConservativeReady(first.round, Some(EventOrder(10, 0, "ten")), 0))
    val work = worker.expectMsgType[ExecuteConservativeBatch]; work.tick shouldBe 10L
    change.send(global, Schedule("run", "scheduled", 20)); change.expectMsg(Scheduled("scheduled"))
    change.send(global, Schedule("run", "late", 10)); change.expectMsgType[ScheduleRejected].id shouldBe "late"
    change.expectNoMessage(100.millis)
    worker.send(global, ConservativeBatchComplete(work.round))
    val frontier = worker.expectMsgType[CollectConservativeReady]
    worker.send(global, ConservativeReady(frontier.round, Some(EventOrder(30, 0, "thirty")), 0))
    change.expectMsg(Execute("run", "scheduled", 20))
    worker.expectNoMessage(150.millis)
    change.send(global, Complete("run", "scheduled", None))
    val after = worker.expectMsgType[CollectConservativeReady]
    worker.send(global, ConservativeReady(after.round, Some(EventOrder(30, 0, "thirty")), 0))
    worker.expectMsgType[ExecuteConservativeBatch].tick shouldBe 30L
    system.stop(global)
  }

  it should "not resume model work after an application failure" in {
    val simulation = TestProbe(); val worker = TestProbe(); val change = TestProbe()
    val global = system.actorOf(Props(new Global(simulation.ref, TestProbe().ref)))
    worker.send(global, JoinRuntimeManager(worker.ref)); worker.expectMsgType[ConservativeMembership]
    change.send(global, BindScheduler("run")); change.expectMsgType[SchedulerBound]
    change.send(global, Schedule("run", "failure", 5)); change.expectMsg(Scheduled("failure"))
    simulation.send(global, StartSimulationTimeEvent(startTick = 0))
    val frontier = worker.expectMsgType[CollectConservativeReady]
    worker.send(global, ConservativeReady(frontier.round, None, 0))
    change.expectMsg(Execute("run", "failure", 5))
    change.send(global, Complete("run", "failure", Some("partial application")))
    simulation.expectMsgType[RuntimeFailure].reason should include("partial application")
    worker.expectMsgType[RuntimeFailure]
    worker.expectNoMessage(100.millis)
    system.stop(global)
  }

  it should "resolve entity ownership asynchronously without holding the active model batch" in {
    val simulation = TestProbe(); val worker = TestProbe(); val change = TestProbe(); val entity = TestProbe()
    val global = system.actorOf(Props(new Global(simulation.ref, TestProbe().ref)))
    worker.send(global, JoinRuntimeManager(worker.ref)); worker.expectMsgType[ConservativeMembership]
    change.send(global, BindScheduler("run")); change.expectMsgType[SchedulerBound]
    simulation.send(global, StartSimulationTimeEvent(startTick = 0))
    val frontier = worker.expectMsgType[CollectConservativeReady]
    worker.send(global, ConservativeReady(frontier.round, Some(EventOrder(10, 0, "ten")), 0))
    val batch = worker.expectMsgType[ExecuteConservativeBatch]
    val target = EntityTarget("example.Entity", "1")
    change.send(global, ResolveEntity("run", 1, target))
    worker.expectMsg(LookupEntity(1, target)); worker.send(global, EntityLocation(1, Some(entity.ref)))
    change.expectMsg(TargetResolved(1, Some(entity.ref), None))
    worker.send(global, ConservativeBatchComplete(batch.round))
    worker.expectMsgType[CollectConservativeReady]
    system.stop(global)
  }
}
