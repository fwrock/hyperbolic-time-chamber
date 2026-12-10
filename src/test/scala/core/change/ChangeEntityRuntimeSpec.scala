package org.interscity.htc.core.change

import com.typesafe.config.ConfigFactory
import io.prometheus.client.CollectorRegistry
import org.apache.pekko.actor.{ActorRef, ActorSystem, ExtendedActorSystem, Props}
import org.apache.pekko.testkit.TestProbe
import org.htc.protobuf.core.entity.event.control.execution.StartSimulationTimeEvent
import org.htc.protobuf.core.entity.event.control.load.InitializeEntityAckEvent
import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.actor.manager.time.{ChannelAwareLocalTimeManager, ChannelClosedGlobalTimeManager}
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.SpontaneousEvent
import org.interscity.htc.core.entity.event.control.load.InitializeEvent
import org.interscity.htc.core.entity.event.data.InitializeData
import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.core.enumeration.{CreationTypeEnum, TimeManagerTypeEnum}
import org.interscity.htc.core.metrics.core.SimulationMetricSet
import org.interscity.htc.core.runtime.conservative.CollectConservativeReady
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

case class ChangeRuntimeState(start: Long = 10L, value: Int = 1, limit: Int = 100) extends BaseState(startTick = start)
private case class HeldChangeFrontier(worker: ActorRef, event: CollectConservativeReady)
private case class ReleaseChangeFrontier(event: CollectConservativeReady)

class ChangeEntityRuntimeSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("ChangeEntityRuntimeSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { Await.ready(system.terminate(), 10.seconds); () }
  private class Global(simulation: ActorRef) extends ChannelClosedGlobalTimeManager(100, false, simulation) {
    override protected lazy val directInteractions = false
    override protected lazy val nodeLocalScheduling = false
    override protected def expectedWorkers = 1
    private lazy val metrics = new SimulationMetricSet(new CollectorRegistry())
    override protected def simulationMetrics = metrics
    override def onStart(): Unit = ()
  }
  private class Worker(global: ActorRef, simulation: ActorRef, gate: ActorRef)
    extends ChannelAwareLocalTimeManager(100, simulation, global) {
    override def handleEvent: Receive = {
      case e: CollectConservativeReady => gate ! HeldChangeFrontier(self, e)
      case ReleaseChangeFrontier(e) => super.handleEvent(e)
      case e => super.handleEvent(e)
    }
  }
  private class Entity(properties: Properties, observer: ActorRef) extends SimulationBaseActor[ChangeRuntimeState](properties) {
    override protected def internStateStrings(s: ChangeRuntimeState): ChangeRuntimeState = s
    override protected def entityChangeHandler = Some(new EntityChangeHandler[ChangeRuntimeState] {
      val modelId = "test"
      val classType = classOf[Entity].getName
      val schema = ChangeFixtures.schema
      def parameters(s: ChangeRuntimeState): String = s"""{"value":${s.value},"limit":${s.limit}}"""
      def applyParameters(s: ChangeRuntimeState, json: String): ChangeRuntimeState =
        s.copy(value = ChangeJson.objectValue(json).get("value").asInt())
    })
    override def actSpontaneous(event: SpontaneousEvent): Unit = {
      observer ! (currentTick -> state.value)
      onFinishSpontaneous(None)
    }
  }

  "an entity change" should "resolve a real runtime-owned actor and affect its next scheduled event without pausing time" in {
    import ChangeWire.*
    val simulation = TestProbe(); val gate = TestProbe(); val observer = TestProbe(); val creator = TestProbe()
    val global = system.actorOf(Props(new Global(simulation.ref)))
    val worker = system.actorOf(Props(new Worker(global, simulation.ref, gate.ref)))
    val properties = Properties(entityId = "1", actorType = CreationTypeEnum.PoolDistributed,
      timeManagers = mutable.Map(TimeManagerTypeEnum.DISCRETE_EVENT -> worker), runtimeCoordinator = Some(global))
    val entity = system.actorOf(Props(new Entity(properties, observer.ref)))
    entity ! InitializeEvent("1", creator.ref, InitializeData(ChangeRuntimeState(), "change-test", creator.ref,
      mutable.Map.empty, timeManagers = properties.timeManagers, runtimeCoordinator = Some(global)))
    creator.expectMsgType[InitializeEntityAckEvent](10.seconds)
    val definition = ChangeFixtures.model.copy(entities = Map(classOf[Entity].getName -> ChangeFixtures.schema))
    val address = system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
    val manager = system.actorOf(Props(new ChangeManager("run", Vector(definition), Set(address), simulation.ref, false) {
      override protected def deliverEntity(target: EntityTarget, message: AnyRef): Unit = entity.tell(message, self)
    }))
    simulation.expectMsg(ChangeManager.Prepared("run"))
    simulation.send(manager, ChangeManager.AttachScheduler(global))
    val client = TestProbe()
    client.send(manager, ChangeRequest("run", "reserve", "test", """{"value":5}""", atTick = Some(50)))
    client.expectMsg(Accepted("reserve", Some(50), "run"))
    simulation.send(global, StartSimulationTimeEvent(startTick = 0))
    val frontier = gate.expectMsgType[HeldChangeFrontier]
    client.send(manager, ChangeRequest("run", "actor", "test", """{"value":9}""",
      entity = Some(EntityTarget(classOf[Entity].getName, "1"))))
    client.expectMsg(Accepted("actor", None, "run")); client.expectMsgType[Applied].id shouldBe "actor"
    observer.expectNoMessage(100.millis)
    worker.tell(ReleaseChangeFrontier(frontier.event), global)
    observer.expectMsg(10L -> 9)
    system.stop(manager); system.stop(global); system.stop(worker); system.stop(entity)
  }
}
