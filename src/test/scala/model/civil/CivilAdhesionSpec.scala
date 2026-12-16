package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilianHandler
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilAdhesionSpec extends AnyFlatSpec with Matchers {
  private class Port(config: CivilConfig, id: Long = 1) extends CivilMobilityPort {
    var civil = CivilState(config).initialized(id)
    var tick = 0L
    var departures = 0
    var routeAvailable = false
    var decisions = 0
    def updateCivil(s: CivilState): Unit = civil = s
    def canChangeActivity: Boolean = true
    def nodeId: Option[Long] = Some(1)
    def atParticipation: Boolean = false
    def atReturn: Boolean = false
    def depart(destination: Long, duration: Long): Boolean = { departures += 1; routeAvailable }
    def returnToRoutine(): Boolean = false
    def restoreRoutine(): Unit = ()
    def report(data: Map[String, Any], label: String): Unit =
      if (label == "civil_adhesion_accepted") decisions += 1
  }
  private val base = CivilConfig(enabled = true, destinationNodeId = Some(2), evaluationIntervalTicks = 1,
    evaluationEndTick = 100, adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(0.5), 42)))

  "Independent adhesion" should "retain an accepted decision through route failure and snapshot restore" in {
    val p = new Port(base)
    val h = new CivilianHandler(p)
    for (tick <- 0L until 20L if p.civil.adhesionAcceptedTick.isEmpty) {
      p.tick = tick
      h.activityWaiting(1000)
    }
    p.civil.adhesionAcceptedTick should not be empty
    p.civil.phase shouldBe ParticipationPhase.Routine
    val acceptedAt = p.civil.adhesionAcceptedTick
    p.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(p.civil))
    p.tick += 1
    p.routeAvailable = true
    h.activityWaiting(1000)
    p.civil.phase shouldBe ParticipationPhase.Outbound
    p.civil.adhesionAcceptedTick shouldBe acceptedAt
    p.decisions shouldBe 1
  }

  it should "replay probabilistic decisions and keep different people heterogeneous" in {
    def accepted(id: Long): Option[Long] = {
      val p = new Port(base, id)
      val h = new CivilianHandler(p)
      for (t <- 0L until 30L if p.civil.adhesionAcceptedTick.isEmpty) {
        p.tick = t
        h.activityWaiting(1000)
      }
      p.civil.adhesionAcceptedTick
    }
    val outcomes = (1L to 30L).map(accepted)
    outcomes shouldBe (1L to 30L).map(accepted)
    outcomes.distinct.size should be > 1
  }

  it should "compose probability adhesion with HAR initialization without using Scheduled's implicit departure" in {
    val har = HarRuntimeConfig(2.3, org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula.Continuous)
    val p = new Port(base.copy(harRuntime = Some(har),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(0))), participationTick = 0))
    new CivilianHandler(p).activityWaiting(1000)
    p.civil.harState should not be empty
    p.civil.adhesionSeed should not be empty
    p.departures shouldBe 0
  }

  it should "prevent new departures after closing and leave Never policies on the routine" in {
    val closed = new Port(base.copy(eventEndTick = Some(5),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled)), participationTick = 5))
    closed.tick = 5
    new CivilianHandler(closed).activityWaiting(1000)
    closed.departures shouldBe 0
    closed.civil.adhesionAcceptedTick shouldBe None
    val never = new Port(base.copy(adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Never)), participationTick = 0))
    new CivilianHandler(never).activityWaiting(1000)
    never.departures shouldBe 0
  }
}
