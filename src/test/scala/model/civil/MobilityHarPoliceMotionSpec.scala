package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.coupling.mobility.mobility.Police
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilityHarPoliceMotionSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilityHarPoliceMotionSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val placement = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.police("mobility")), 100),
    PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
  private val order = HarOfficerOrder(5, 1, Point2(3.5, 0.5), 0.5, Point2(0.5, 0.5), 2)
  private class Rig {
    val probe = TestProbe()
    val sent = mutable.ArrayBuffer.empty[AnyRef]
    class Officer extends Police(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      state = PersonState(civilPolice = Some(PoliceState(PoliceConfig(har = Some(HarPoliceConfig(
        CivilEntityRef(1000, CivilActorClasses.PoliceTeam)))))), spatialActivityHold = Some(SpatialActivityHold(domain, 1, placement)))
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit = sent += data
      override protected def report(data: Any, label: String): Unit = ()
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def input(data: AnyRef, tick: Long, id: Long, cls: String): Unit = {
        currentTick = tick
        actInteractWith(ActorInteractionEvent(tick, tick, id, cls, "", cls, data = data, resourceId = "test"))
      }
      def snapshot(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val officer = TestActorRef[Officer](Props(new Officer), parent, "100").underlyingActor
    officer.init()
    def command(o: HarOfficerOrder = order, id: Long = 1000): Unit = officer.input(o, o.issuedTick, id, CivilActorClasses.PoliceTeam)
    def reply(status: SpatialWalkStatus = SpatialWalkStatus.Holding, id: Long = 10, seq: Long = 0): Unit =
      officer.input(SpatialHoldMoveReply(1, 1, seq, status,
        Some(if (status == SpatialWalkStatus.Holding) placement.copy(footprint = PedestrianFootprint(Pose2(Point2(1.5, 0.5))), revision = 1) else placement),
        if (status == SpatialWalkStatus.Holding) 1 else 0, 6), 6, id, "mobility.actor.Node")
  }
  "HAR physical police orders" should "authenticate the team, clamp pursuit to formation, and reject repeated orders" in {
    val r = new Rig
    r.command(id = 2000)
    r.sent shouldBe empty
    r.command()
    val move = r.sent.collect { case m: MoveSpatialHold => m }.head
    move.target shouldBe Point2(2.5, 0.5)
    move.maxDistanceMeters shouldBe 1
    r.command()
    r.sent.count(_.isInstanceOf[MoveSpatialHold]) shouldBe 1
  }
  it should "restore a pending domain reply and apply distance and position only once" in {
    val r = new Rig
    r.command()
    r.officer.snapshot()
    r.reply(id = 99)
    r.reply(seq = 99)
    r.officer.data.civilPolice.get.harMotion.pending should not be empty
    r.reply()
    r.officer.data.totalDistanceTraveled shouldBe 1
    r.officer.data.spatialActivityHold.get.placement.revision shouldBe 1
    r.sent.collect { case e: HarOfficerMotionObserved => e.sample.position } shouldBe Seq(Point2(1.5, 0.5))
    r.reply()
    r.officer.data.totalDistanceTraveled shouldBe 1
  }
  it should "preserve occupied positions and serialize a queued order during the domain exchange" in {
    val r = new Rig
    r.command()
    r.command(order.copy(issuedTick = 6))
    r.officer.snapshot()
    r.reply(SpatialWalkStatus.Occupied)
    r.officer.data.totalDistanceTraveled shouldBe 0
    r.officer.data.spatialActivityHold.get.placement shouldBe placement
    r.sent.collect { case e: HarOfficerMotionObserved => e.sample.position } shouldBe Seq(Point2(0.5, 0.5))
    r.sent.count(_.isInstanceOf[MoveSpatialHold]) shouldBe 2
    r.officer.data.civilPolice.get.harMotion.pending.get.motionId shouldBe 2
  }
}
