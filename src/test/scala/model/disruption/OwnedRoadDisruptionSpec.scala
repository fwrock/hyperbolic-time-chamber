package org.interscity.htc.model.disruption

import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class OwnedRoadDisruptionSpec extends AnyFlatSpec with Matchers {
  private val source = DynamicDisruptionSource(500L, "civil.actor.CivilEnvironment")
  private val other = DynamicDisruptionSource(600L, source.classType)
  private val config = DynamicDisruptionConfig(true, List(source, other))
  private val block = RoadRestriction(blockPassage = true)
  private class Fixture(initial: List[RoadDisruption] = Nil) {
    var events = initial
    var ledger = DynamicDisruptionLedger()
    def update(command: OwnedDisruptionUpdate, now: Long, owner: DynamicDisruptionSource = source,
      micro: Boolean = false): OwnedDisruptionMutation = {
      val result = OwnedRoadDisruption(config, ledger, events, owner, command, now, 2, 100.0, micro)
      ledger = result.ledger
      events = result.events
      result
    }
  }
  private def activate(revision: Long, begin: Long, end: Long, spec: RoadRestriction = block) =
    OwnedDisruptionUpdate("protest", revision, begin, Some(end), Some(spec))

  "Owned road disruptions" should "preserve scheduled incidents and other owners when one source clears" in {
    val scheduled = RoadDisruption("flood", 0, 100, speedFactor = 0.5)
    val f = new Fixture(List(scheduled))
    f.update(activate(1, 10, 100), 0).accepted shouldBe true
    f.update(activate(1, 10, 100), 0, other).accepted shouldBe true
    f.update(OwnedDisruptionUpdate("protest", 2, 20), 19).accepted shouldBe true
    f.events.find(_.id == "flood") shouldBe Some(scheduled)
    RoadDisruption.conditions(f.events, 2, 21).entryAllowed shouldBe false
    f.update(OwnedDisruptionUpdate("protest", 2, 30), 29, other)
    val cleared = RoadDisruption.conditions(f.events, 2, 31)
    cleared.entryAllowed shouldBe true
    cleared.movementFactor shouldBe 0.5
    cleared.activeIds shouldBe List("flood")
  }

  it should "keep actual past slowdown and blockage intervals after early clearance" in {
    val f = new Fixture()
    f.update(activate(1, 10, 100, RoadRestriction(speedFactor = 0.5)), 0)
    f.update(activate(2, 20, 100), 19)
    f.update(OwnedDisruptionUpdate("protest", 3, 25), 24)
    RoadDisruption.progress(f.events, 2, 0, 30) shouldBe 20.0
    RoadDisruption.nextEvaluation(f.events, 2, 0, 100, 30) shouldBe Some(110L)
    f.events.map(e => (e.beginTick, e.endTick)) shouldBe List((10L, 20L), (20L, 25L))
  }

  it should "renew a live lease without growing history or retroactively filling expired gaps" in {
    val f = new Fixture()
    f.update(activate(1, 1, 20), 0)
    f.update(activate(2, 11, 30), 10)
    f.events.size shouldBe 1
    f.events.head.beginTick shouldBe 1L
    f.events.head.endTick shouldBe 30L
    f.update(activate(3, 41, 60), 40)
    f.events.size shouldBe 2
    RoadDisruption.conditions(f.events, 2, 35).entryAllowed shouldBe true
  }

  it should "cancel a future clearance when reactivated before that clearance takes effect" in {
    val f = new Fixture()
    f.update(activate(1, 1, 100), 0)
    f.update(OwnedDisruptionUpdate("protest", 2, 20), 10)
    f.update(activate(3, 16, 50), 15)
    f.events.size shouldBe 1
    f.events.head.endTick shouldBe 50L
    RoadDisruption.conditions(f.events, 2, 25).entryAllowed shouldBe false
  }

  it should "remove a canceled future activation without manufacturing a zero-length interval" in {
    val f = new Fixture()
    f.update(activate(1, 10, 100), 0)
    f.update(OwnedDisruptionUpdate("protest", 2, 5), 1)
    f.events shouldBe Nil
  }

  it should "reject conflicting revisions and leave duplicate or superseded deliveries idempotent" in {
    val f = new Fixture()
    val command = activate(2, 10, 100)
    f.update(command, 0)
    val before = f.events
    f.update(command, 20).reason shouldBe OwnedDisruptionReason.Duplicate
    f.update(activate(1, 5, 50), 20).reason shouldBe OwnedDisruptionReason.Superseded
    f.update(activate(2, 10, 101), 20).reason shouldBe OwnedDisruptionReason.RevisionConflict
    f.events shouldBe before
    f.update(activate(3, 20, 100), 20).reason shouldBe OwnedDisruptionReason.PastEffectiveTick
    f.events shouldBe before
  }

  it should "reject unauthorized owners and unsupported geometry without changing the link" in {
    val f = new Fixture()
    f.update(activate(1, 1, 100), 0, source.copy(id = 700)).reason shouldBe OwnedDisruptionReason.Unauthorized
    f.update(activate(1, 1, 100, RoadRestriction(fromPositionMeters = 20)), 0).reason shouldBe OwnedDisruptionReason.InvalidRestriction
    f.update(activate(1, 1, 100, RoadRestriction(closedLanes = List(3))), 0, micro = true).reason shouldBe OwnedDisruptionReason.InvalidRestriction
    f.events shouldBe Nil
    f.ledger.slots shouldBe empty
    val denied = OwnedRoadDisruption(DynamicDisruptionConfig(), f.ledger, f.events, source, activate(1, 1, 10), 0, 2, 100, false)
    denied.reason shouldBe OwnedDisruptionReason.Disabled
  }

  it should "restore ownership, revision and temporal history from JSON" in {
    val f = new Fixture()
    f.update(activate(1, 1, 30), 0)
    f.ledger = JsonUtil.fromJson[DynamicDisruptionLedger](JsonUtil.toJson(f.ledger))
    f.events = JsonUtil.fromJsonList[RoadDisruption](JsonUtil.toJson(f.events)).toList
    f.update(OwnedDisruptionUpdate("protest", 2, 10), 9)
    f.events.head.endTick shouldBe 10L
    f.update(activate(1, 1, 30), 10).reason shouldBe OwnedDisruptionReason.Superseded
  }
}
