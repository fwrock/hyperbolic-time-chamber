package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.actor.DamageableItem
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarDamageableItemSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("HarDamageableItemSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:item", SpatialGrid(Point2(0, 0), 0.25),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 4, 4)))))
  private val config = SpatialLinkConfig("item", SpatialTopologyResources.sha256(topology.definition))
  private val body = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.DamageableItem), 100), PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
  private class Rig {
    val probe = TestProbe()
    val sent = mutable.Buffer.empty[AnyRef]
    class Item extends DamageableItem(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      state = DamageableItemState(endTick = 20, domain = domain, position = Point2(0.5, 0.5), topology = HarDamageableItemSpec.this.config,
        resistance = 1, respawnDelayTicks = 2, impact = HarImpactConfig(0.5))
      override protected def itemTopology(c: SpatialLinkConfig) = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit = { sent += data; () }
      override protected def report(data: Any, label: String): Unit = ()
      def init(): Unit = onFinishInitialize()
      def data = state
      def wake(at: Long): Unit = { currentTick = at; actSpontaneous(SpontaneousEvent(at, probe.ref)) }
      def input(data: AnyRef, at: Long, id: Long = 10, cls: String = "hybrid.actor.Node"): Unit = {
        currentTick = at
        actInteractWith(ActorInteractionEvent(at, at, id, cls, "", cls, data = data, resourceId = "test"))
      }
      def restore(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val item = TestActorRef[Item](Props(new Item), parent, "100").underlyingActor
    item.init()
    def place(): Unit = {
      item.wake(0)
      item.input(SpatialWalkReply(1, 0, SpatialWalkStatus.Started, Some(body), 0, 1), 1)
      item.input(SpatialWalkUpdate(1, body, 0, true, 2), 2)
    }
  }
  "HAR damageable item actor" should "hold an authoritative body, restore a hit and wait for release before respawning" in {
    val r = new Rig; r.place()
    r.item.data.phase shouldBe HarItemPhase.Active
    val attacker = SpatialPlacement(SpatialEntityRef(CivilActorClasses.civilian("hybrid"), 7), PedestrianFootprint(Pose2(Point2(0.75, 0.5))))
    r.item.input(HarPhysicalAttack(1, 3, Point2(0.5, 0.5), 0.5, 2), 4, 7, CivilActorClasses.civilian("hybrid"))
    val query = r.sent.collect { case q: SpatialDomainObservationRequest => q }.last
    r.item.restore()
    val reply = SpatialDomainObservationReply(query.observationId, 0, domain, 3, SpatialObservationStatus.Complete, Vector(body, attacker))
    r.item.input(reply, 4, 999)
    r.item.data.remainingResistance shouldBe Some(1.0)
    r.item.input(reply, 4)
    r.item.data.phase shouldBe HarItemPhase.Releasing
    r.item.data.remainingResistance shouldBe Some(-1.0)
    r.item.data.hold should not be empty
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 1
    r.item.restore()
    r.item.input(SpatialWalkReply(1, 0, SpatialWalkStatus.Cancelled, Some(body), 0, 5), 5)
    r.item.data.hold shouldBe None
    r.item.data.phase shouldBe HarItemPhase.Removed
    r.item.wake(6)
    r.sent.count(_.isInstanceOf[BeginSpatialWalk]) shouldBe 1
    r.item.wake(7)
    r.sent.collect { case q: BeginSpatialWalk => q.generation }.toVector shouldBe Vector(1L, 2L)
    r.item.input(SpatialWalkUpdate(1, body, 0, true, 8), 8)
    r.item.data.phase shouldBe HarItemPhase.Admitting
    r.item.data.remainingResistance shouldBe Some(1.0)
  }
  it should "retry occupied admission and answer attacks while inactive" in {
    val r = new Rig
    r.item.wake(0)
    r.item.input(SpatialWalkReply(1, 0, SpatialWalkStatus.Occupied, None, 0, 1), 1)
    r.item.data.phase shouldBe HarItemPhase.Waiting
    r.item.input(HarPhysicalAttack(1, 1, Point2(0.5, 0.5), 0.5, 1), 2, 7, CivilActorClasses.civilian("hybrid"))
    r.sent.collect { case q: HarPhysicalAttackReply => q.result }.last shouldBe HarAttackResult.Disabled
    r.item.wake(2)
    r.item.data.generation shouldBe 2
  }
  it should "release its body at the configured end and remain a passive typed responder" in {
    val r = new Rig; r.place(); r.item.wake(20)
    r.item.data.phase shouldBe HarItemPhase.Releasing
    r.item.input(SpatialWalkReply(1, 0, SpatialWalkStatus.Cancelled, Some(body), 0, 21), 21)
    r.item.data.phase shouldBe HarItemPhase.Closed
    r.item.wake(22)
    r.sent.count(_.isInstanceOf[BeginSpatialWalk]) shouldBe 1
  }
}
