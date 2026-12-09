package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilRoadCoupling
import org.interscity.htc.model.disruption.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class CivilRoadCouplingSpec extends AnyFlatSpec with Matchers {
  private val rule = CivilRoadRule("site", List(1L), List(CivilRoadTarget(10L)), activationCount = 2, clearanceCount = 0)
  private val config = CivilRoadConfig(enabled = true, endTick = 100L, rules = List(rule))
  private class Fixture(c: CivilRoadConfig = config) {
    var tick = 0L
    var state = CivilEnvironmentState(roadCoupling = Some(c))
    val sent = mutable.Buffer.empty[(CivilRoadTarget, OwnedDisruptionUpdate)]
    val handler = new CivilRoadCoupling(() => state, s => state = s, () => tick,
      (target, update) => { sent += target -> update; () }, (_, _) => ())
    def population(n: Int): Unit = state = state.copy(members = (1 to n).map(i => s"citizen:$i" ->
      List(CivilPresence(-1, 1, CivilStatus.Active, true, ParticipationPhase.Present))).toMap)
    def ack(link: Long = 10L, accepted: Boolean = true): Unit = {
      val key = CivilRoadCoupling.key("site", link)
      val pending = state.roadPending(key)
      handler.acknowledged(key, OwnedDisruptionAck("site", pending.update.revision, 0L, accepted,
        if (accepted) OwnedDisruptionReason.Applied else OwnedDisruptionReason.Disabled, pending.update.revision))
    }
  }

  "Civil road occupancy" should "count actual site presence and exclude travelers, routine actives and detainees" in {
    val present = CivilPresence(-1, 1, CivilStatus.Active, true, ParticipationPhase.Present)
    val state = CivilEnvironmentState(members = Map("present" -> List(present),
      "routine" -> List(present.copy(phase = ParticipationPhase.Routine)),
      "moving" -> List(present.copy(stationary = false)), "far" -> List(present.copy(nodeId = 2)),
      "held" -> List(present.copy(status = CivilStatus.Detained)),
      "quiet" -> List(present.copy(status = CivilStatus.Inactive))))
    CivilRoadCoupling.count(state, rule, 0L) shouldBe 1
    CivilRoadCoupling.count(state, rule.copy(count = CivilOccupancyCount.AllPresent), 0L) shouldBe 2
  }

  it should "apply configurable hysteresis, holds and minimum physical active time" in {
    val heldRule = rule.copy(activationHoldTicks = 20, clearanceHoldTicks = 10, minimumActiveTicks = 30)
    var state = CivilRoadRuleState()
    state = CivilRoadCoupling.evaluate(state, heldRule, 2, 0, config)
    state.active shouldBe false
    state = CivilRoadCoupling.evaluate(state, heldRule, 2, 20, config)
    state.active shouldBe true
    state.activatedTick shouldBe Some(21L)
    state = CivilRoadCoupling.evaluate(state, heldRule, 0, 30, config)
    state = CivilRoadCoupling.evaluate(state, heldRule, 0, 40, config)
    state.active shouldBe true
    CivilRoadCoupling.evaluate(state, heldRule, 0, 55, config).active shouldBe false
  }

  it should "queue clearance behind a pending activation instead of overwriting its reply obligation" in {
    val f = new Fixture()
    f.population(2)
    f.handler.onTick() shouldBe Some(10L)
    val original = f.sent.head._2
    f.population(0)
    f.tick = 10
    f.handler.onTick()
    f.sent.size shouldBe 1
    f.state.roadPending.values.head.update shouldBe original
    f.ack()
    f.tick = 20
    f.handler.onTick()
    f.sent.size shouldBe 2
    f.sent.last._2.restriction shouldBe None
    f.sent.last._2.revision shouldBe 2L
    f.ack()
    f.state.roadApplied.values.head.active shouldBe false
  }

  it should "renew leases while occupied and clear at the end of the configured window" in {
    val f = new Fixture()
    f.population(2)
    f.handler.onTick()
    f.sent.head._2.effectiveTick shouldBe 1L
    f.sent.head._2.validUntilTick shouldBe Some(30L)
    f.ack()
    f.tick = 10
    f.handler.onTick()
    f.sent.last._2.validUntilTick shouldBe Some(40L)
    f.ack()
    f.tick = 100
    f.handler.onTick() shouldBe None
    f.sent.last._2.restriction shouldBe None
    f.ack()
    f.handler.nextWake() shouldBe None
  }

  it should "isolate rejected targets and compensate accepted siblings with clearance" in {
    val f = new Fixture(config.copy(rules = List(rule.copy(targets = List(CivilRoadTarget(10L), CivilRoadTarget(20L))))))
    f.population(2)
    f.handler.onTick()
    f.ack(10, accepted = false)
    f.ack(20)
    f.tick = 10
    f.handler.onTick()
    f.sent.last._1.linkId shouldBe 20L
    f.sent.last._2.restriction shouldBe None
    f.sent.count(_._1.linkId == 10L) shouldBe 1
    f.state.roadRules("site").disabledByError shouldBe true
  }

  it should "restore a pending command and threshold memory without resetting revision" in {
    val f = new Fixture()
    f.population(2)
    f.handler.onTick()
    val restored = JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(f.state))
    restored shouldBe f.state
    f.state = restored
    f.ack()
    f.tick = 10
    f.handler.onTick()
    f.sent.last._2.revision shouldBe 2L
  }

  it should "reject invalid thresholds, expiry timing and empty enabled rules" in {
    an[IllegalArgumentException] should be thrownBy rule.copy(clearanceCount = 2)
    an[IllegalArgumentException] should be thrownBy config.copy(activationDelayTicks = 0)
    an[IllegalArgumentException] should be thrownBy config.copy(leaseTicks = 10)
    an[IllegalArgumentException] should be thrownBy config.copy(rules = Nil)
    an[IllegalArgumentException] should be thrownBy config.copy(endTick = Long.MaxValue)
  }
}
