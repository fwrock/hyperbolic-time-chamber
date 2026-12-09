package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.event.DetainCivilian
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilianHandler
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class CivilDetentionSpec extends AnyFlatSpec with Matchers {
  private class Port extends CivilMobilityPort {
    var civil = CivilState(CivilConfig(enabled = true, destinationNodeId = Some(1L)),
      status = CivilStatus.Active, phase = ParticipationPhase.Present,
      mobilityWakeTick = Some(100L), presentUntilTick = Some(100L))
    var tick = 0L
    var safe = true
    var canceled = 0
    val wakes = mutable.Buffer.empty[Long]
    val releases = mutable.Buffer.empty[String]
    def updateCivil(s: CivilState): Unit = civil = s
    def canChangeActivity: Boolean = safe && civil.detention.isEmpty && civil.pendingPerception.isEmpty
    override def canDetain: Boolean = safe
    def nodeId: Option[Long] = Some(1L)
    def atParticipation: Boolean = true
    def atReturn: Boolean = false
    def depart(destination: Long, duration: Long): Boolean = false
    def returnToRoutine(): Boolean = true
    def restoreRoutine(): Unit = ()
    override def cancelCivilPerception(): Unit = { canceled += 1 }
    override def scheduleCivilWake(tick: Long): Unit = { wakes += tick; () }
    override def notifyCustodyReleased(id: String): Unit = { releases += id; () }
    def report(data: Map[String, Any], label: String): Unit = ()
  }

  "Civil detention" should "pause movement, cancel a perception wait and release once at the configured deadline" in {
    val p = new Port
    p.civil = p.civil.copy(pendingPerception = Some(CivilPendingPerception(1, 1, 0)))
    val handler = new CivilianHandler(p)
    val outcome = handler.detain(DetainCivilian("a", 1, 20))
    outcome.accepted shouldBe true
    p.civil.status shouldBe CivilStatus.Detained
    p.civil.pendingPerception shouldBe None
    p.canceled shouldBe 1
    p.wakes.toList shouldBe List(20L)
    p.tick = 10
    handler.beforeMobilityWake() shouldBe Some(20L)
    p.nodeId shouldBe Some(1L)
    p.tick = 20
    handler.beforeMobilityWake() shouldBe Some(21L)
    p.civil.phase shouldBe ParticipationPhase.Returning
    p.civil.status shouldBe CivilStatus.Inactive
    p.releases.toList shouldBe List("a")
    handler.detain(DetainCivilian("a", 1, 20)).reason shouldBe CivilArrestReason.StaleRequest
  }

  it should "make duplicate commands idempotent and reject a second concurrent sentence" in {
    val p = new Port
    val handler = new CivilianHandler(p)
    handler.detain(DetainCivilian("a", 1, 20))
    p.tick = 10
    handler.detain(DetainCivilian("a", 1, 20)).releaseTick shouldBe Some(20L)
    handler.detain(DetainCivilian("b", 1, 20)).reason shouldBe CivilArrestReason.AlreadyDetained
    p.wakes.size shouldBe 1
    p.civil.detention.get.releaseTick shouldBe 20L
  }

  it should "validate current physical location, active state, safe activity boundary and sentence limit" in {
    val p = new Port
    val handler = new CivilianHandler(p)
    handler.detain(DetainCivilian("a", 2, 20)).reason shouldBe CivilArrestReason.WrongLocation
    handler.detain(DetainCivilian("a", 1, 86401)).reason shouldBe CivilArrestReason.DurationOutOfRange
    p.safe = false
    handler.detain(DetainCivilian("a", 1, 20)).reason shouldBe CivilArrestReason.NotStationaryActive
    p.safe = true
    p.civil = p.civil.copy(status = CivilStatus.Inactive)
    handler.detain(DetainCivilian("a", 1, 20)).accepted shouldBe false
    p.wakes shouldBe empty
    p.civil.detention shouldBe None
  }

  for ((clock, expected) <- List(CivilDetentionClock.KeepDeadline -> 100L, CivilDetentionClock.PauseActivity -> 120L)) {
    it should s"apply $clock to the suspended routine activity" in {
      val p = new Port
      p.civil = p.civil.copy(phase = ParticipationPhase.Routine,
        config = p.civil.config.copy(detention = CivilDetentionConfig(activityClock = clock)))
      val handler = new CivilianHandler(p)
      handler.detain(DetainCivilian("a", 1, 20))
      p.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(p.civil))
      p.tick = 20
      handler.beforeMobilityWake()
      p.civil.mobilityWakeTick shouldBe Some(expected)
      p.civil.detention shouldBe None
      p.civil.lastReleasedArrestId shouldBe Some("a")
    }
  }

  it should "honor reevaluation at the site instead of forcing a return" in {
    val p = new Port
    p.civil = p.civil.copy(config = p.civil.config.copy(
      detention = CivilDetentionConfig(releasePolicy = CivilReleasePolicy.ReevaluateAtLocation)))
    val handler = new CivilianHandler(p)
    handler.detain(DetainCivilian("a", 1, 20))
    p.tick = 20
    handler.beforeMobilityWake()
    p.civil.phase shouldBe ParticipationPhase.Present
    p.civil.status shouldBe CivilStatus.Inactive
    p.civil.presentUntilTick shouldBe Some(100L)
  }
}
