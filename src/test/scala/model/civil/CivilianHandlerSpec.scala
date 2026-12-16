package org.interscity.htc.model.civil

import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilianHandler
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilianHandlerSpec extends AnyFlatSpec with Matchers {
  private class Port(config: CivilConfig) extends CivilMobilityPort {
    var civil: CivilState = CivilState(config)
    var tick = 0L
    var canChangeActivity = true
    var evaluations: List[Long] = Nil
    def updateCivil(value: CivilState): Unit = civil = value
    def nodeId: Option[Long] = Some(1L)
    def atParticipation: Boolean = false
    def atReturn: Boolean = false
    def depart(destination: Long, duration: Long): Boolean = false
    def returnToRoutine(): Boolean = false
    def restoreRoutine(): Unit = ()
    def report(data: Map[String, Any], label: String): Unit =
      if (label == "civil_evaluation") evaluations = evaluations :+ tick
  }

  "Civil evaluations" should "preserve their minimum interval at activity arrivals near the window end" in {
    val port = new Port(CivilConfig(enabled = true, destinationNodeId = Some(2L),
      evaluationIntervalTicks = 10L, evaluationEndTick = 25L, participationTick = 20L))
    val handler = new CivilianHandler(port)
    for (tick <- List(0L, 10L, 20L, 24L, 25L)) {
      port.tick = tick
      handler.activityWaiting(500L)
    }
    port.evaluations shouldBe List(0L, 10L, 20L)
  }

  it should "wake at the configured start without advancing a dwelling person's mobility" in {
    val port = new Port(CivilConfig(enabled = true, destinationNodeId = Some(2L),
      evaluationStartTick = 15L))
    val handler = new CivilianHandler(port)
    handler.activityWaiting(500L) shouldBe 15L
    port.evaluations shouldBe Nil
    port.tick = 15L
    handler.beforeMobilityWake() shouldBe Some(75L)
    port.civil.mobilityWakeTick shouldBe Some(500L)
    port.evaluations shouldBe List(15L)
  }

  it should "leave mobility in control while an interaction or trip prevents activity changes" in {
    val port = new Port(CivilConfig(enabled = true, destinationNodeId = Some(2L)))
    val handler = new CivilianHandler(port)
    port.canChangeActivity = false
    val before = port.civil
    handler.activityWaiting(500L) shouldBe 500L
    handler.beforeMobilityWake() shouldBe None
    port.civil shouldBe before
    port.evaluations shouldBe Nil
  }

  it should "resume an overdue social evaluation after the last local movement reply" in {
    val spatial = CivilSpatialConfig(org.interscity.htc.model.spatial.walking.SpatialLinkConfig("site", "0" * 64),
      siteMotion = Some(CivilSiteMotionConfig(Vector(org.interscity.htc.model.spatial.geometry.Point2(1.5, 0.5)))))
    val port = new Port(CivilConfig(enabled = true, destinationNodeId = Some(2), participationTick = 0,
      evaluationIntervalTicks = 2, evaluationEndTick = 100, spatialWalking = Some(spatial)))
    port.tick = 15
    port.civil = port.civil.copy(phase = ParticipationPhase.Present, nextEvaluationTick = Some(15),
      presentUntilTick = Some(25), mobilityWakeTick = Some(25))
    new CivilianHandler(port).siteMotionReceived(reached = true) shouldBe 16L
    port.civil.nextSiteMoveTick shouldBe None
    port.civil.presentUntilTick shouldBe Some(25L)
  }
}
