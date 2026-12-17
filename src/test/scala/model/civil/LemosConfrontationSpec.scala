package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.DetainCivilian
import org.interscity.htc.model.civil.support.CivilianHandler
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class LemosConfrontationSpec extends AnyFlatSpec with Matchers {
  private class Port {
    var tick = 10L
    var civil = CivilState(CivilConfig(enabled = true, behavior = CivilBehaviorKind.Lemos2015, destinationNodeId = Some(1),
      environment = Some(CivilEnvironmentRef(500)), evaluationEndTick = 10), status = CivilStatus.Active,
      phase = ParticipationPhase.Present, mobilityWakeTick = Some(100), presentUntilTick = Some(100))
    val reports = mutable.Buffer.empty[(String, Map[String, Any])]
    val wakes = mutable.Buffer.empty[Long]
    var returns = 0
    val adapter = new CivilMobilityPort {
      def civil: CivilState = Port.this.civil
      def updateCivil(s: CivilState): Unit = Port.this.civil = s
      def tick: Long = Port.this.tick
      def canChangeActivity: Boolean = civil.detention.isEmpty
      def nodeId: Option[Long] = Some(1)
      def atParticipation: Boolean = true
      def atReturn: Boolean = false
      def depart(destination: Long, duration: Long): Boolean = false
      def returnToRoutine(): Boolean = { returns += 1; true }
      def restoreRoutine(): Unit = ()
      override def scheduleCivilWake(tick: Long): Unit = { wakes += tick; () }
      def report(data: Map[String, Any], label: String): Unit = { reports += label -> data; () }
    }
    val handler = new CivilianHandler(adapter)
  }

  "Lemos confrontation" should "hold the citizen for Fd, start jail once, and restore an ongoing confrontation" in {
    val p = new Port
    val result = p.handler.detain(DetainCivilian("capture", 1, 5, confrontationTicks = 4))
    result.accepted shouldBe true
    result.confrontationUntilTick shouldBe Some(14L)
    result.releaseTick shouldBe Some(19L)
    p.civil.status shouldBe CivilStatus.Fighting
    p.wakes.toList shouldBe List(14L)
    p.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(p.civil))
    p.tick = 12
    p.handler.beforeMobilityWake() shouldBe Some(14L)
    p.handler.detain(DetainCivilian("capture", 1, 5, 4)) shouldBe result
    p.handler.detain(DetainCivilian("other", 1, 5, 4)).reason shouldBe CivilArrestReason.AlreadyDetained
    p.tick = 14
    p.handler.beforeMobilityWake() shouldBe Some(19L)
    p.civil.status shouldBe CivilStatus.Detained
    p.handler.beforeMobilityWake() shouldBe Some(19L)
    p.reports.count(_._1 == "civil_detained") shouldBe 1
    p.tick = 19
    p.handler.beforeMobilityWake() shouldBe Some(20L)
    p.civil.detention shouldBe None
    p.civil.status shouldBe CivilStatus.Inactive
    p.returns shouldBe 1
    p.handler.detain(DetainCivilian("capture", 1, 5, 4)).reason shouldBe CivilArrestReason.StaleRequest
  }

  it should "support immediate capture and zero jail without scheduling a same-tick wake" in {
    val p = new Port
    val result = p.handler.detain(DetainCivilian("zero", 1, 0))
    result.accepted shouldBe true
    result.releaseTick shouldBe Some(10L)
    result.confrontationUntilTick shouldBe None
    p.civil.detention shouldBe None
    p.civil.lastReleasedArrestId shouldBe Some("zero")
    p.wakes.toList shouldBe List(11L)
    p.reports.map(_._1).toList shouldBe List("civil_detained", "civil_released")
    val fightOnly = new Port
    fightOnly.handler.detain(DetainCivilian("fight-only", 1, 0, 4)).releaseTick shouldBe Some(14L)
    fightOnly.tick = 14
    fightOnly.handler.beforeMobilityWake() shouldBe Some(15L)
    fightOnly.civil.detention shouldBe None
    fightOnly.reports.map(_._1).toList shouldBe List("civil_confrontation_started", "civil_detained", "civil_released", "civil_transition")
  }

  it should "keep legacy capture timing and reject overflow or confrontation on other behavior profiles" in {
    val p = new Port
    p.civil = p.civil.copy(config = p.civil.config.copy(behavior = CivilBehaviorKind.Epstein))
    p.handler.detain(DetainCivilian("fight", 1, 5, 1)).accepted shouldBe false
    p.handler.detain(DetainCivilian("zero", 1, 0)).accepted shouldBe false
    p.handler.detain(DetainCivilian("normal", 1, 5)).releaseTick shouldBe Some(15L)
    p.civil.status shouldBe CivilStatus.Detained
    val overflow = new Port
    overflow.handler.detain(DetainCivilian("overflow", 1, 1, Long.MaxValue)).reason shouldBe CivilArrestReason.DurationOutOfRange
    overflow.civil.detention shouldBe None
  }
}
