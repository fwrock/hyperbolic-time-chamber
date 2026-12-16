package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarRetreatSpec extends AnyFlatSpec with Matchers {
  private val cfg = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, endTick = 20,
    individual = HarConfig(initialEnergy = 1.5), initialMode = HarMode.Retreat, retreat = Some(HarRetreatConfig(0.25)))
  private val body = SpatialPlacement(SpatialEntityRef(CivilActorClasses.civilian("hybrid"), 100), PedestrianFootprint(Pose2(Point2(1, 1))))
  private val held = SpatialActivityHold(SpatialDomainRef(SpatialDomainKind.Node, 10), 1, body)
  private val officer = SpatialPlacement(SpatialEntityRef(CivilActorClasses.police("hybrid"), 1), PedestrianFootprint(Pose2(Point2(2, 1))))
  private class Rig extends HarRetreatPort {
    var civil = CivilState(CivilConfig(harRuntime = Some(cfg))).initialized(100).copy(
      harRuntime = HarRuntimeState(HarRuntimePhase.Running, lastWakeTick = 4, mobilityWakeTick = Some(25)))
    def updateCivil(s: CivilState): Unit = civil = s
    var tick = 4L
    var hold: Option[SpatialActivityHold] = Some(held)
    var observation: Option[SpatialObservation] = Some(SpatialObservation(1, 3, SpatialObservationStatus.Complete, Point2(1, 1), Vector(officer)))
    var available = true
    var owned = true
    def owns(target: Point2, domain: SpatialDomainRef): Boolean = owned
    val moves = mutable.Buffer.empty[MoveSpatialHold]
    val reports = mutable.Buffer.empty[String]
    def move(pending: HarRetreatPending, command: MoveSpatialHold): Unit = { moves += command; () }
    def report(data: Map[String, Any], label: String): Unit = { reports += label; () }
    val handler = new HarRetreatHandler(this)
  }
  "HAR retreat" should "move away from the closest visible police without spending energy before confirmation" in {
    val r = new Rig
    r.handler.attempt() shouldBe true
    r.moves.head.target shouldBe Point2(0.75, 1)
    r.civil.harState.get.energy shouldBe 1.5
    r.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(r.civil))
    r.handler.attempt() shouldBe true
    r.moves.size shouldBe 1
    r.tick = 5
    r.handler.completed(SpatialHoldMoveReply(1, 1, 0, SpatialWalkStatus.Holding, Some(body), 0.25, 5))
    r.civil.harState.get.energy shouldBe 0.5
    r.civil.harState.get.beliefs.triedRetreat shouldBe true
    r.civil.harRetreat.lastReceipt.get.pending.issuedTick shouldBe 4
  }
  it should "keep energy and retreat memory unchanged after occupied movement and reject another domain before sending" in {
    val r = new Rig
    r.handler.attempt(); r.tick = 5
    r.handler.completed(SpatialHoldMoveReply(1, 1, 0, SpatialWalkStatus.Occupied, Some(body), 0, 5))
    r.civil.harState.get.energy shouldBe 1.5
    r.civil.harState.get.beliefs.triedRetreat shouldBe false
    val boundary = new Rig; boundary.owned = false
    boundary.handler.attempt() shouldBe false
    boundary.moves shouldBe empty
    boundary.reports should contain("har_retreat_blocked")
  }
  it should "charge the confirmed interval fraction and never start after depletion or at an activity boundary" in {
    val r = new Rig
    r.handler.attempt(); r.tick = 5
    r.handler.completed(SpatialHoldMoveReply(1, 1, 0, SpatialWalkStatus.Holding, Some(body), 0.125, 5))
    r.civil.harState.get.energy shouldBe 1
    val exhausted = new Rig
    exhausted.civil = exhausted.civil.copy(harState = exhausted.civil.harState.map(_.copy(energy = 0)))
    exhausted.handler.attempt() shouldBe false
    val deadline = new Rig
    deadline.civil = deadline.civil.copy(harRuntime = deadline.civil.harRuntime.copy(mobilityWakeTick = Some(5)))
    deadline.handler.attempt() shouldBe false
  }
}
