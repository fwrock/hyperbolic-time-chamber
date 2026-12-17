package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.coupling.mobility.mobility.{Civilian, Police}
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilitySpatialPerceptionSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilitySpatialPerceptionSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:vision", SpatialGrid(Point2(0, 0), 1),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 8, 3)))))
  private val config = SpatialLinkConfig("vision", SpatialTopologyResources.sha256(topology.definition))
  private trait View {
    def init(): Unit
    def data: PersonState
    def wake(): Unit
    def input(reply: SpatialDomainObservationReply, source: Long = 10): Unit
    def save(): MigrationSnapshot
    def restore(snapshot: MigrationSnapshot): Unit
  }
  private class Rig(police: Boolean) {
    val probe = TestProbe()
    var next: Option[Long] = None
    val queries = mutable.ArrayBuffer.empty[SpatialDomainObservationRequest]
    val actorClass = StringUtil.getModelClassName(if (police) CivilActorClasses.police("mobility") else CivilActorClasses.civilian("mobility"))
    val observer = SpatialPlacement(SpatialEntityRef(actorClass, 100), PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
    def initial = PersonState(originalPlan = List(Activity("home", 10, AtTick(100))), scheduleAlreadyTruncated = true,
      spatialActivityHold = Some(SpatialActivityHold(domain, 1, observer)), spatialVision = Some(SpatialVisionConfig(config, 3)))
    class Citizen extends Civilian(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) with View {
      state = initial
      override protected def perceptionTopology(c: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        data match { case q: SpatialDomainObservationRequest => queries += q; case _ => () }
      override protected def onFinishSpontaneous(at: Option[Tick], destruct: Boolean): Unit = { next = at; super.onFinishSpontaneous(at, destruct) }
      override protected def report(data: Any, label: String): Unit = ()
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def wake(): Unit = { currentTick = 3; actSpontaneous(SpontaneousEvent(3, probe.ref)) }
      def input(reply: SpatialDomainObservationReply, source: Long): Unit = {
        currentTick = 3
        actInteractWith(ActorInteractionEvent(3, 3, source, "mobility.actor.Node", "", "mobility.actor.Node", data = reply, resourceId = "test"))
      }
      def save(): MigrationSnapshot = buildMigrationSnapshot()
      def restore(snapshot: MigrationSnapshot): Unit = applyMigrationSnapshot(snapshot)
    }
    class Officer extends Police(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) with View {
      state = initial
      override protected def perceptionTopology(c: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        data match { case q: SpatialDomainObservationRequest => queries += q; case _ => () }
      override protected def onFinishSpontaneous(at: Option[Tick], destruct: Boolean): Unit = { next = at; super.onFinishSpontaneous(at, destruct) }
      override protected def report(data: Any, label: String): Unit = ()
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def wake(): Unit = { currentTick = 3; actSpontaneous(SpontaneousEvent(3, probe.ref)) }
      def input(reply: SpatialDomainObservationReply, source: Long): Unit = {
        currentTick = 3
        actInteractWith(ActorInteractionEvent(3, 3, source, "mobility.actor.Node", "", "mobility.actor.Node", data = reply, resourceId = "test"))
      }
      def save(): MigrationSnapshot = buildMigrationSnapshot()
      def restore(snapshot: MigrationSnapshot): Unit = applyMigrationSnapshot(snapshot)
    }
    val parent = TestActorRef[Actor](Props.empty)
    val person: View = if (police) TestActorRef[Officer](Props(new Officer), parent, "100").underlyingActor
      else TestActorRef[Citizen](Props(new Citizen), parent, "100").underlyingActor
    person.init()
    def answer(status: SpatialObservationStatus = SpatialObservationStatus.Complete): SpatialDomainObservationReply = {
      val query = queries.head
      SpatialDomainObservationReply(query.observationId, 0, domain, 2, status, Vector(observer,
        SpatialPlacement(SpatialEntityRef("other", 101), PedestrianFootprint(Pose2(Point2(2.5, 0.5))))))
    }
  }

  for (police <- List(false, true)) {
    "Shared mobility Person perception" should s"observe with the inherited API for police=$police and ignore repeated or forged replies" in {
      val rig = new Rig(police)
      rig.person.wake()
      rig.queries.size shouldBe 1
      rig.person.data.pendingSpatialObservation should not be empty
      val reply = rig.answer()
      rig.person.input(reply, source = 999)
      rig.person.data.pendingSpatialObservation should not be empty
      rig.person.input(reply)
      rig.person.data.pendingSpatialObservation shouldBe None
      rig.person.data.lastSpatialObservation.get.status shouldBe SpatialObservationStatus.Complete
      rig.person.data.lastSpatialObservation.get.visible.map(_.entity.id) shouldBe Vector(101L)
      rig.next shouldBe Some(100L)
      val state = rig.person.data
      rig.person.input(reply)
      rig.person.data shouldBe state
    }

    it should s"restore a pending observation for police=$police and preserve an unavailable result" in {
      val rig = new Rig(police)
      rig.person.wake()
      rig.person.restore(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(rig.person.save())))
      rig.person.input(rig.answer(SpatialObservationStatus.HistoryUnavailable))
      rig.person.data.pendingSpatialObservation shouldBe None
      rig.person.data.lastSpatialObservation.get.status shouldBe SpatialObservationStatus.HistoryUnavailable
      rig.person.data.lastSpatialObservation.get.visible shouldBe empty
      rig.next shouldBe Some(100L)
    }
  }
}
