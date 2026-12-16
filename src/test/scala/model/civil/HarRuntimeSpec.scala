package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarRuntimeSpec extends AnyFlatSpec with Matchers {
  private val cfg = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, startTick = 4, endTick = 20,
    individual = HarConfig(grievance = Some(1), riskAversion = Some(0), violenceThreshold = 0.2))
  private def officer(id: Long, x: Double) = SpatialPlacement(SpatialEntityRef(CivilActorClasses.police("hybrid"), id),
    PedestrianFootprint(Pose2(Point2(x, 0))))
  private val citizen = CivilEntityRef(90, CivilActorClasses.civilian("hybrid"))
  private val peer = SpatialPlacement(SpatialEntityRef(citizen.classType, citizen.id), PedestrianFootprint(Pose2(Point2(1, 0))))
  private def seen(at: Long = 3, values: Vector[SpatialPlacement] = Vector.empty) =
    SpatialObservation(1, at, SpatialObservationStatus.Complete, Point2(0, 0), values)
  private class Rig extends HarRuntimePort {
    var civil = CivilState(CivilConfig(harRuntime = Some(cfg))).initialized(100)
    def updateCivil(s: CivilState): Unit = civil = s
    var tick = 2L
    var eligible = true
    var physicalReady = true
    var observation = Some(seen()): Option[SpatialObservation]
    val asks = mutable.Buffer.empty[CivilEntityRef]
    val reports = mutable.Buffer.empty[(String, Map[String, Any])]
    var completions = 0
    def query(target: CivilEntityRef, request: HarObserveCivilSignal): Unit = { asks += target; () }
    def completed(): Unit = completions += 1
    def report(data: Map[String, Any], label: String): Unit = { reports += label -> data; () }
    val h = new HarRuntimeHandler(this)
    def restore(): Unit = civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(civil))
  }
  "HAR runtime frames" should "use potential self, explicit risk variants, strict incursion range and inclusive three-to-one counts" in {
    val values = Vector(officer(1, 2.0), officer(2, 2.1), officer(3, 3.0))
    val frame = HarRuntimeFrame.build(cfg, seen(values = values), Vector.empty)
    frame.arrestProbability shouldBe (-math.expm1(-6.9) +- 1e-12)
    frame.events.count(_.kind == HarEventKind.SpatialIncursion) shouldBe 1
    frame.events.count(_.kind == HarEventKind.Outnumbered) shouldBe 1
    val neighbors = Vector(HarCivilSignalReply(0, 3, citizen, HarCivilSignalStatus.Complete, Some(HarMode.Violent), Some(2)))
    val floor = HarRuntimeFrame.build(cfg.copy(riskFormula = EpsteinRiskFormula.NetLogoFloor), seen(values = Vector(officer(1, 2))), neighbors)
    floor.arrestProbability shouldBe 0
    frame.completedAction shouldBe HarCompletedAction()
    frame.arrestOtherAround shouldBe false
    frame.surrounded shouldBe false
  }
  "HAR native cycle" should "schedule within an activity, advance consecutive physical frames once and leave energy unchanged without physical actions" in {
    val r = new Rig
    r.h.activityWaiting(25) shouldBe 4
    r.tick = 4; r.h.beforeWake()
    r.civil.harState.get.mode shouldBe HarMode.Violent
    r.civil.harState.get.lastFrame.get.tick shouldBe 3
    r.civil.harState.get.energy shouldBe 300
    r.h.schedule(None) shouldBe Some(5L)
    r.restore(); r.h.beforeWake()
    r.reports.count(_._1 == "har_runtime_step") shouldBe 1
    r.tick = 5; r.observation = Some(seen(4)); r.h.beforeWake()
    r.civil.harState.get.lastFrame.get.tick shouldBe 4
    r.reports.count(_._1 == "har_runtime_step") shouldBe 2
    r.tick = 20; r.h.beforeWake()
    r.civil.harRuntime.phase shouldBe HarRuntimePhase.Completed
    r.h.schedule(None) shouldBe Some(25L)
    r.tick = 25; r.h.schedule(None) shouldBe None
  }
  it should "restore a pending neighboring signal and apply its prior mode before resuming the actor" in {
    val r = new Rig
    r.tick = 4; r.observation = Some(seen(values = Vector(peer, officer(1, 1))))
    r.h.beforeWake()
    r.asks shouldBe Seq(citizen)
    r.civil.harState.get.lastFrame shouldBe None
    r.restore()
    r.h.replied(HarCivilSignalReply(0, 3, citizen, HarCivilSignalStatus.Complete, Some(HarMode.Violent), Some(2)))
    r.civil.harRuntime.pending shouldBe None
    r.completions shouldBe 1
    r.civil.harState.get.lastFrame.get.arrestProbability shouldBe (-math.expm1(-1.15) +- 1e-12)
    r.civil.harState.get.policeLiking.head.value should be < 0.0
  }
  it should "wait for initial geometry, then suspend on missing information or a skipped physical cycle without replaying stale decisions" in {
    val r = new Rig
    r.tick = 4; r.observation = None; r.h.beforeWake()
    r.civil.harRuntime.phase shouldBe HarRuntimePhase.Waiting
    r.tick = 5; r.observation = Some(seen(4)); r.h.beforeWake()
    val previous = r.civil.harState
    r.tick = 6; r.observation = None; r.h.beforeWake()
    r.civil.harRuntime.phase shouldBe HarRuntimePhase.Suspended
    r.civil.harState shouldBe previous
    r.tick = 7; r.observation = Some(seen(6)); r.h.beforeWake()
    r.civil.harState shouldBe previous
    val skipped = new Rig
    skipped.tick = 4; skipped.h.beforeWake()
    skipped.tick = 6; skipped.observation = Some(seen(5)); skipped.h.beforeWake()
    skipped.civil.harRuntime.failure shouldBe Some("SkippedCycle")
  }
  it should "make suspended signals unavailable and treat a closed runtime window as inactive" in {
    val r = new Rig
    r.civil = r.civil.copy(config = r.civil.config.copy(harPerception = Some(HarCivilPerceptionConfig(2))))
    r.tick = 4; r.observation = Some(seen(values = Vector(peer))); r.h.beforeWake()
    r.h.replied(HarCivilSignalReply(0, 3, citizen, HarCivilSignalStatus.Unavailable))
    val suspended = HarCivilSignals.refresh(r.civil, 4)
    suspended.harSignalHistory.head.status shouldBe HarCivilSignalStatus.Unavailable
    val closed = HarCivilSignals.refresh(suspended.copy(harRuntime = suspended.harRuntime.copy(phase = HarRuntimePhase.Completed)), 5)
    closed.harSignalHistory.head.status shouldBe HarCivilSignalStatus.NotHar
  }
  it should "keep HAR separate from legacy decision models while allowing Scheduled participation" in {
    noException should be thrownBy CivilConfig(enabled = true, destinationNodeId = Some(1), harRuntime = Some(cfg))
    an[IllegalArgumentException] should be thrownBy CivilConfig(enabled = true, destinationNodeId = Some(1),
      behavior = CivilBehaviorKind.Epstein, environment = Some(CivilEnvironmentRef(1)), harRuntime = Some(cfg))
    an[IllegalArgumentException] should be thrownBy cfg.copy(individual = HarConfig(stepSeconds = 2))
  }
}
