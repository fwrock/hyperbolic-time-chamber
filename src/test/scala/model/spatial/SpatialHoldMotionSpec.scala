package org.interscity.htc.model.spatial

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class SpatialHoldMotionSpec extends AnyFlatSpec with Matchers {
  private val topology = SpatialTestNetwork.rectangle(0, 0, 8, 3)
  private val config = SpatialLinkConfig("hold", SpatialTopologyResources.sha256(topology.definition))
  private def entity(id: Long) = SpatialEntityRef(
    org.interscity.htc.core.util.str.StringUtil.getModelClassName("hybrid.actor.Person"), id)
  private def record(id: Long, x: Double, walking: Boolean = false): SpatialWalkRecord = {
    val placement = SpatialPlacement(entity(id), PedestrianFootprint(Pose2(Point2(x, 0.5))))
    val route = SpatialWalkRoute(1, if (walking) Vector(Point2(x, 0.5), Point2(5.5, 0.5)) else Vector(Point2(x, 0.5)),
      1, holdAtDestination = true)
    SpatialWalkRecord(entity(id), 1, "hybrid.actor.Person", Some(BeginSpatialWalk(1, 10, 20, route)),
      if (walking) SpatialWalkStatus.Started else SpatialWalkStatus.Holding, Some(placement),
      nextPoint = if (walking) 1 else 0)
  }
  private class Rig(records: Vector[SpatialWalkRecord], enabled: Boolean = true) {
    var tick = 0L
    var state = Option.when(enabled)(SpatialLinkState(config,
      snapshot = SpatialSnapshot(placements = records.flatMap(_.placement)), records = records))
    val messages = mutable.ArrayBuffer.empty[AnyRef]
    val handler = new SpatialLinkWalkingHandler(() => state, s => state = Some(s), () => 1L,
      () => (10L, 20L), () => tick, _ => topology, (_, _, data, _) => messages += data, _ => (), (_, _) => ())
    def command(id: Long, value: SpatialWalkCommand, seq: Long = 1): Unit =
      handler.receive(ActorInteractionEvent(tick, tick, id, entity(id).classType, "", entity(id).classType,
        data = value, resourceId = "test", seq = seq), value)
    def move(id: Long, target: Double, motion: Long = 1, revision: Long = 0): Unit =
      command(id, MoveSpatialHold(1, motion, revision, Point2(target, 0.5), 1))
    def step(at: Long): Unit = { tick = at; handler.onTick(); handler.validate() }
    def replies: Vector[SpatialHoldMoveReply] = messages.collect { case r: SpatialHoldMoveReply => r }.toVector
    def position(id: Long): Point2 = state.get.records.find(_.entity.id == id).get.placement.get.footprint.pose.position
    def restore(): Unit = state = state.map(s => JsonUtil.fromJson[SpatialLinkState](JsonUtil.toJson(s)))
  }

  "Held activity motion" should "resolve competition deterministically and preserve the rejected origin" in {
    val a = new Rig(Vector(record(1, 0.5), record(2, 2.5)))
    val b = new Rig(Vector(record(1, 0.5), record(2, 2.5)))
    a.move(2, 1.5); a.move(1, 1.5)
    b.move(1, 1.5); b.move(2, 1.5)
    a.step(1); b.step(1)
    a.state shouldBe b.state
    a.replies shouldBe b.replies
    a.position(1) shouldBe Point2(1.5, 0.5)
    a.position(2) shouldBe Point2(2.5, 0.5)
    a.replies.map(_.status) shouldBe Vector(SpatialWalkStatus.Holding, SpatialWalkStatus.Occupied)
    a.state.get.records.map(_.status).distinct shouldBe Vector(SpatialWalkStatus.Holding)
  }

  it should "resolve held motion and walking traffic in the same interval without an artificial stationary blockage" in {
    val rig = new Rig(Vector(record(1, 0.5, walking = true), record(2, 1.5)))
    rig.move(2, 2.5)
    rig.step(1)
    rig.position(1) shouldBe Point2(1.5, 0.5)
    rig.position(2) shouldBe Point2(2.5, 0.5)
  }

  it should "restore pending and completed commands and replay the result without moving twice" in {
    val rig = new Rig(Vector(record(1, 0.5)))
    rig.move(1, 5.5)
    rig.restore(); rig.step(10)
    rig.position(1) shouldBe Point2(1.5, 0.5)
    val before = rig.state.get.snapshot
    val reply = rig.replies.last
    rig.restore(); rig.move(1, 5.5); rig.step(11)
    rig.state.get.snapshot.placements shouldBe before.placements
    rig.replies.last shouldBe reply
    rig.move(1, 2.5, motion = 2, revision = 0); rig.step(12)
    rig.replies.last.status shouldBe SpatialWalkStatus.StaleRevision
    rig.position(1) shouldBe Point2(1.5, 0.5)
  }

  it should "retain an occupied cell when a sweep crosses an occupant or leaves the surface" in {
    val rig = new Rig(Vector(record(1, 0.5), record(2, 1.5), record(3, 7.5)))
    rig.move(1, 2.5); rig.move(3, 8.5); rig.step(1)
    rig.position(1) shouldBe Point2(0.5, 0.5)
    rig.position(3) shouldBe Point2(7.5, 0.5)
    rig.replies.map(r => r.placement.get.entity.id -> r.status).toMap shouldBe
      Map(1L -> SpatialWalkStatus.Occupied, 3L -> SpatialWalkStatus.InvalidRoute)
  }

  it should "honor cancellation before a concurrent move and reject disabled or excessive requests with a reply" in {
    val rig = new Rig(Vector(record(1, 0.5)))
    rig.move(1, 1.5); rig.command(1, CancelSpatialWalk(1)); rig.step(1)
    rig.replies.last.status shouldBe SpatialWalkStatus.StaleGeneration
    rig.state.get.snapshot.placements shouldBe empty
    val disabled = new Rig(Vector.empty, enabled = false)
    disabled.move(1, 1.5)
    disabled.replies.last.status shouldBe SpatialWalkStatus.Disabled
    val fast = new Rig(Vector(record(1, 0.5)))
    fast.command(1, MoveSpatialHold(1, 1, 0, Point2(2.5, 0.5), 2)); fast.step(1)
    fast.replies.last.status shouldBe SpatialWalkStatus.InvalidRoute
    fast.position(1) shouldBe Point2(0.5, 0.5)
  }
}
