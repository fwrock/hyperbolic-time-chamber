package org.interscity.htc.model.spatial

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class SpatialLinkWalkingSpec extends AnyFlatSpec with Matchers {
  private val topology = SpatialTestNetwork.rectangle(0, 0, 8, 3)
  private val config = SpatialLinkConfig("walkway", SpatialTopologyResources.sha256(topology.definition))
  private val route = SpatialWalkRoute(1L, Vector(Point2(0.5, 0.5), Point2(4.5, 0.5)), 1.0)
  private def begin(generation: Long = 1L, path: SpatialWalkRoute = route) = BeginSpatialWalk(generation, 10L, 20L, path)
  private class Rig(enabled: Boolean = true, limits: SpatialLinkConfig = config) {
    var state = Option.when(enabled)(SpatialLinkState(limits))
    var tick = 0L
    val messages = mutable.ArrayBuffer.empty[(Long, AnyRef)]
    val reports = mutable.ArrayBuffer.empty[(String, Map[String, Any])]
    val schedules = mutable.ArrayBuffer.empty[Long]
    val handler = new SpatialLinkWalkingHandler(() => state, s => state = Some(s), () => 1L,
      () => (10L, 20L), () => tick, _ => topology,
      (id, _, data, _) => messages += id -> data, t => schedules += t,
      (data, label) => reports += label -> data)
    def command(id: Long, value: SpatialWalkCommand, seq: Long = 7L): Unit =
      handler.receive(ActorInteractionEvent(tick, tick, id, "hybrid.actor.Person", "", "hybrid.actor.Person",
        data = value, resourceId = "test", seq = seq), value)
    def step(at: Long): Option[Long] = { tick = at; handler.onTick() }
    def replies: Vector[SpatialWalkReply] = messages.collect { case (_, r: SpatialWalkReply) => r }.toVector
    def updates: Vector[SpatialWalkUpdate] = messages.collect { case (_, r: SpatialWalkUpdate) => r }.toVector
    def restore(): Unit = state = state.map(s => JsonUtil.fromJson[SpatialLinkState](JsonUtil.toJson(s)))
  }

  "Physical link walking" should "close admission at the next boundary and move only in following intervals" in {
    val rig = new Rig
    rig.command(1, begin())
    rig.messages shouldBe empty
    rig.schedules.toList shouldBe List(1L)
    rig.step(1) shouldBe Some(2L)
    rig.replies.head.status shouldBe SpatialWalkStatus.Started
    rig.replies.head.requestSeq shouldBe 7L
    rig.updates shouldBe empty
    rig.step(2)
    rig.updates.last.placement.footprint.pose.position shouldBe Point2(1.5, 0.5)
    rig.step(3); rig.step(4)
    rig.step(5) shouldBe None
    rig.updates.last.completed shouldBe true
    rig.updates.last.distanceMeters shouldBe 4.0
    rig.state.get.snapshot.placements shouldBe empty
    rig.handler.validate()
  }

  it should "choose competing admissions independently of mailbox arrival order and return an explicit retry" in {
    val a = new Rig; val b = new Rig
    a.command(2, begin()); a.command(1, begin())
    b.command(1, begin()); b.command(2, begin())
    a.step(1); b.step(1)
    a.state shouldBe b.state
    a.messages.toVector shouldBe b.messages.toVector
    a.replies.map(_.status) shouldBe Vector(SpatialWalkStatus.Started, SpatialWalkStatus.Occupied)
    a.replies.last.retryAt shouldBe Some(2L)
    a.step(2)
    a.command(2, begin(), 8L)
    a.step(3)
    a.replies.last.status shouldBe SpatialWalkStatus.Started
    a.state.get.snapshot.placements.size shouldBe 2
  }

  it should "wait behind a stationary occupant instead of completing from a forecast arrival" in {
    val rig = new Rig
    rig.command(1, begin(path = route.copy(speedMetersPerSecond = 0.1)))
    rig.command(2, begin(path = route.copy(points = Vector(Point2(0.5, 1.5), Point2(0.5, 0.5)),
      speedMetersPerSecond = 2.0)))
    rig.step(1)
    for (tick <- 2L to 4L) rig.step(tick)
    val waiting = rig.state.get.records.find(_.entity.id == 2L).get
    waiting.status shouldBe SpatialWalkStatus.Started
    waiting.distanceMeters shouldBe 0.0
    waiting.placement.get.footprint.pose.position shouldBe Point2(0.5, 1.5)
  }

  it should "persist pending replies and active progress through JSON restore" in {
    val rig = new Rig
    rig.command(9007199254740993L, begin(), 42L)
    rig.restore(); rig.handler.validate()
    rig.step(1); rig.step(2)
    rig.restore(); rig.handler.validate()
    rig.step(3); rig.step(4); rig.step(5)
    rig.updates.last.placement.entity.id shouldBe 9007199254740993L
    rig.updates.last.completed shouldBe true
    rig.updates.last.distanceMeters shouldBe 4.0
    rig.replies.head.requestSeq shouldBe 42L
  }

  it should "make repeated begin and completion commands idempotent without resetting distance or resurrecting occupants" in {
    val rig = new Rig
    rig.command(1, begin()); rig.command(1, begin())
    rig.step(1); rig.step(2)
    rig.command(1, begin(), 8L)
    rig.step(3)
    rig.replies.last.distanceMeters shouldBe 2.0
    rig.state.get.snapshot.placements.size shouldBe 1
    rig.step(4); rig.step(5)
    rig.command(1, begin(), 9L)
    rig.step(6) shouldBe None
    rig.replies.last.status shouldBe SpatialWalkStatus.Completed
    rig.state.get.snapshot.placements shouldBe empty
    rig.command(1, begin(2), 10L)
    rig.step(7)
    rig.replies.last.status shouldBe SpatialWalkStatus.Started
    rig.command(1, CancelSpatialWalk(1), 11L)
    rig.step(8)
    rig.replies.last.status shouldBe SpatialWalkStatus.StaleGeneration
    rig.state.get.snapshot.placements.size shouldBe 1
  }

  it should "cancel pending admission in either arrival order and reject a late begin of the cancelled generation" in {
    for (cancelFirst <- Seq(true, false)) {
      val rig = new Rig
      val commands = Vector[SpatialWalkCommand](begin(), CancelSpatialWalk(1))
      (if (cancelFirst) commands.reverse else commands).foreach(rig.command(1, _))
      rig.step(1) shouldBe None
      rig.state.get.snapshot.placements shouldBe empty
      rig.replies.map(_.status) shouldBe Vector(SpatialWalkStatus.Cancelled, SpatialWalkStatus.Cancelled)
      rig.command(1, begin(), 10)
      rig.step(2) shouldBe None
      rig.replies.last.status shouldBe SpatialWalkStatus.Cancelled
    }
  }

  it should "release an active walk at the command boundary and stop waking an empty link" in {
    val rig = new Rig
    rig.command(1, begin()); rig.step(1)
    rig.command(1, CancelSpatialWalk(1), 8)
    rig.restore()
    rig.step(2) shouldBe None
    rig.state.get.snapshot.placements shouldBe empty
    rig.replies.last.status shouldBe SpatialWalkStatus.Cancelled
    rig.command(1, CancelSpatialWalk(1), 9)
    rig.step(3) shouldBe None
    rig.replies.last.status shouldBe SpatialWalkStatus.Cancelled
  }

  it should "answer disabled, invalid, exhausted and mismatched requests without allocating occupants" in {
    val disabled = new Rig(enabled = false)
    disabled.command(1, begin())
    disabled.replies.head.status shouldBe SpatialWalkStatus.Disabled
    disabled.schedules shouldBe empty
    val invalid = new Rig
    invalid.command(1, begin(path = route.copy(points = Vector(Point2(0.5, 0.5), Point2(9.5, 0.5)))))
    invalid.step(1) shouldBe None
    invalid.replies.last.status shouldBe SpatialWalkStatus.InvalidRoute
    val full = new Rig(limits = config.copy(maxEntities = 1, maxPendingCommands = 1))
    full.command(1, begin()); full.command(2, begin())
    full.replies.last.status shouldBe SpatialWalkStatus.BudgetExceeded
    full.step(1)
    full.command(2, begin()); full.step(2)
    full.replies.last.status shouldBe SpatialWalkStatus.BudgetExceeded
    full.command(1, begin(path = route.copy(speedMetersPerSecond = 2)))
    full.step(3)
    full.replies.last.status shouldBe SpatialWalkStatus.InvalidRoute
  }

  it should "apply a same-tick command to a later batch regardless of tick delivery order" in {
    val a = new Rig; val b = new Rig
    a.command(1, begin()); b.command(1, begin())
    a.step(1); b.step(1)
    a.tick = 2L; a.command(2, begin(path = route.copy(points = route.points.map(p => Point2(p.x, 1.5)))))
    a.step(2)
    b.step(2); b.command(2, begin(path = route.copy(points = route.points.map(p => Point2(p.x, 1.5)))))
    a.step(3); b.step(3)
    a.state shouldBe b.state
    a.messages.toVector shouldBe b.messages.toVector
  }

  "Read-only topology resources" should "share prepared geometry and reject a different pinned hash or resource identity" in {
    val resource = SpatialTopologyResources.prepare("walkway", topology.definition)
    val first = SpatialTopologyResources.select(resource, config)
    (SpatialTopologyResources.select(resource, config) eq first) shouldBe true
    an[IllegalArgumentException] should be thrownBy SpatialTopologyResources.select(resource, config.copy(topologySha256 = "0" * 64))
    an[IllegalArgumentException] should be thrownBy SpatialTopologyResources.select(resource, config.copy(topologyId = "other"))
    val changed = topology.definition.copy(grid = topology.grid.copy(cellSizeMeters = 0.5))
    an[IllegalArgumentException] should be thrownBy SpatialTopologyResources.select(SpatialTopologyResources.prepare("walkway", changed), config)
  }

  "Physical person progress" should "ignore stale generations and duplicate or regressing updates" in {
    val initial = SpatialPersonWalk(1, begin())
    val placement = SpatialTestNetwork.person(1, 0.5, 0.5)
    val started = SpatialPersonWalking.reply(initial, SpatialWalkReply(1, 7, SpatialWalkStatus.Started,
      Some(placement), 0, 1))
    val update = SpatialWalkUpdate(1, placement.copy(revision = 1), 1.0, false, 2)
    val next = SpatialPersonWalking.update(started, update).get
    SpatialPersonWalking.update(next, update) shouldBe None
    SpatialPersonWalking.update(next, update.copy(generation = 2, tick = 3)) shouldBe None
    SpatialPersonWalking.update(next, update.copy(distanceMeters = 0, tick = 3)) shouldBe None
    SpatialPersonWalking.update(next, update.copy(placement = placement.copy(entity = SpatialEntityRef("other", 1)), tick = 3)) shouldBe None
  }
}
