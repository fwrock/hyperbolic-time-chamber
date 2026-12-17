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

class HarMissionPerceptionSpec extends AnyFlatSpec with Matchers {
  private val team = CivilEntityRef(1000, CivilActorClasses.PoliceTeam)
  private val worker = CivilEntityRef(10001, CivilActorClasses.ArrestTeam)
  private val citizen = CivilEntityRef(100, CivilActorClasses.civilian("hybrid"))
  private val officers = (1L to 3L).map(id => CivilEntityRef(id, CivilActorClasses.police("hybrid"))).toVector
  private val assignment = HarCaptureAssignment(worker, 1, citizen)
  private val config = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, startTick = 4, endTick = 20,
    individual = HarConfig(grievance = Some(0), riskAversion = Some(1)), captureTeamPerception = true)
  private val observation = SpatialObservation(1, 3, SpatialObservationStatus.Complete, Point2(0, 0), officers.map(r =>
    SpatialPlacement(SpatialEntityRef(r.classType, r.id), PedestrianFootprint(Pose2(Point2(1, 0))))))
  private def missions(target: CivilEntityRef = citizen, previous: Double = 2) = officers.map(r =>
    HarPoliceMissionReply(0, 3, r, HarSampleStatus.Complete, Some(assignment.copy(target = target)), Some(Point2(previous, 0))))

  "Police mission signals" should "serve the previous tick, restore history and ignore another team or an old worker's cancellation" in {
    var s = HarPoliceMissionSignals.initialize(PoliceState(PoliceConfig(har = Some(HarPoliceConfig(team)))), 0)
    s = HarPoliceMissionSignals.record(s, Some(assignment), 3)
    HarPoliceMissionSignals.reply(s, officers.head, citizen, HarObservePoliceMission(2), 1, 3).capture shouldBe None
    s = JsonUtil.fromJson[PoliceState](JsonUtil.toJson(s))
    HarPoliceMissionSignals.reply(s, officers.head, citizen, HarObservePoliceMission(3), 1, 4).capture shouldBe Some(assignment)
    val end = HarOfficerMissionEnded(worker, 1)
    HarPoliceMissionSignals.ended(s, citizen, end, 4) shouldBe s
    HarPoliceMissionSignals.ended(s, team, end.copy(generation = 2), 4) shouldBe s
    val closed = HarPoliceMissionSignals.ended(s, team, end, 4)
    HarPoliceMissionSignals.reply(closed, officers.head, citizen, HarObservePoliceMission(3), 1, 4).capture shouldBe Some(assignment)
    HarPoliceMissionSignals.reply(closed, officers.head, citizen, HarObservePoliceMission(4), 1, 5).capture shouldBe None
    HarPoliceMissionSignals.ended(closed, team, end, 5) shouldBe closed
  }
  it should "keep movement evidence stable before and after the current tick's physical reply" in {
    var s = HarPoliceMissionSignals.record(PoliceState(PoliceConfig(har = Some(HarPoliceConfig(team)))), Some(assignment), 0)
    s = s.copy(harPerception = s.harPerception.copy(positions = Vector(
      HarOfficerPhysicalSample(officers.head, 3, Point2(1, 0)), HarOfficerPhysicalSample(officers.head, 2, Point2(2, 0)))))
    val query = HarObservePoliceMission(3)
    val before = HarPoliceMissionSignals.reply(s, officers.head, citizen.copy(id = 101), query, 1, 4)
    val after = HarPoliceMissionSignals.reply(s.copy(harPerception = s.harPerception.copy(positions =
      HarOfficerPhysicalSample(officers.head, 4, Point2(0.5, 0)) +: s.harPerception.positions)), officers.head, citizen.copy(id = 101), query, 1, 4)
    before shouldBe after
    before.previousPosition shouldBe Some(Point2(2, 0))
    HarPoliceMissionSignals.reply(s.copy(harPerception = HarPolicePerceptionState()), officers.head,
      citizen.copy(id = 101), query, 1, 4).status shouldBe HarSampleStatus.Unavailable
    HarPoliceMissionSignals.reply(s, officers.head, team, query, 1, 4).status shouldBe HarSampleStatus.Invalid
  }
  "HAR capture events" should "produce one direct event per real mission and make a violent target retreat" in {
    val frame = HarRuntimeFrame.build(config, observation, Vector.empty, Some(citizen), missions())
    frame.events.count(_.kind == HarEventKind.BeingArrested) shouldBe 1
    frame.events.exists(_.kind == HarEventKind.FeelingArrested) shouldBe false
    frame.events.find(_.kind == HarEventKind.BeingArrested).get.officer shouldBe None
    val initial = HarInitialization.initialize(config.individual, 100).copy(mode = HarMode.Violent)
    HarCore.step(initial, frame).toOption.get.mode shouldBe HarMode.Retreat
  }
  it should "produce perceived arrest only for an approaching assigned group targeting someone else" in {
    val frame = HarRuntimeFrame.build(config, observation, Vector.empty, Some(citizen), missions(citizen.copy(id = 101)))
    frame.events.count(_.kind == HarEventKind.FeelingArrested) shouldBe 1
    frame.events.exists(_.kind == HarEventKind.BeingArrested) shouldBe false
    val initial = HarInitialization.initialize(config.individual, 100)
    HarCore.step(initial, frame).toOption.get.mode shouldBe HarMode.Retreat
    HarCore.step(initial.copy(mode = HarMode.Violent), frame).toOption.get.mode shouldBe HarMode.Violent
    HarRuntimeFrame.build(config, observation, Vector.empty, Some(citizen), missions(citizen.copy(id = 101), previous = 1))
      .events.exists(_.kind == HarEventKind.FeelingArrested) shouldBe false
    HarRuntimeFrame.build(config, observation, Vector.empty).events.exists(e =>
      e.kind == HarEventKind.FeelingArrested || e.kind == HarEventKind.BeingArrested) shouldBe false
  }
  "HAR pursuit" should "select only violent new targets while tracking a reserved target after retreat" in {
    val roster = officers.map(r => HarTeamMember(r, Point2(1, 0)))
    val target = HarDetectedTarget(citizen, Point2(1, 0), HarMode.Violent, 2)
    val claim = HarCaptureClaim(team, worker, 1, target, roster)
    val views = roster.map(r => HarOfficerObservation(r.officer, 3, 3, Point2(1, 0), Vector(target.copy(mode = HarMode.Retreat))))
    val s = PoliceTeamState(endTick = 20, registry = CivilEnvironmentRef(500), members = roster,
      captureActorIdBase = 10000, observations = views, trackModeChanges = true)
    HarTeamPolicy.select(s, 4) shouldBe None
    val sample = HarTeamPolicy.sample(s, claim, 3, 0)
    sample.status shouldBe HarSampleStatus.Complete
    HarTeamPolicy.sample(s.copy(trackModeChanges = false), claim, 3, 0).status shouldBe HarSampleStatus.TargetLost
    val child = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim, trackModeChanges = true)
    HarTeamPolicy.progress(child, sample).stage shouldBe HarCaptureStage.Ready
    HarTeamPolicy.progress(child.copy(trackModeChanges = false), sample).progress shouldBe 0
  }
  it should "clear each member's exact mission once when the worker closes" in {
    val roster = officers.map(r => HarTeamMember(r, Point2(1, 0)))
    val claim = HarCaptureClaim(team, worker, 1, HarDetectedTarget(citizen, Point2(1, 0), HarMode.Violent, 2), roster)
    var s = PoliceTeamState(endTick = 20, registry = CivilEnvironmentRef(500), members = roster,
      captureActorIdBase = 10000, missions = Vector(HarTeamMission(claim)))
    val sent = mutable.Buffer.empty[AnyRef]
    val handler = new HarTeamHandler(() => s, value => s = value, () => team, () => 4,
      (_, _) => (), (_, message) => { sent += message; () }, (_, _) => (), _ => (), (_, _) => ())
    handler.closed(worker, 2); handler.closed(worker, 1); handler.closed(worker, 1)
    sent.collect { case e: HarOfficerMissionEnded => e }.size shouldBe 3
    s.missions shouldBe empty
  }
  it should "stop assigning a withdrawn member without accepting a stale rejoin or requiring its observations" in {
    val roster = officers.map(r => HarTeamMember(r, Point2(1, 0)))
    val target = HarDetectedTarget(citizen, Point2(1, 0), HarMode.Violent, 10)
    val claim = HarCaptureClaim(team, worker, 1, target, roster)
    var s = PoliceTeamState(endTick = 20, registry = CivilEnvironmentRef(500), members = roster,
      captureActorIdBase = 10000, missions = Vector(HarTeamMission(claim)))
    val sent = mutable.Buffer.empty[(CivilEntityRef, AnyRef)]
    val handler = new HarTeamHandler(() => s, value => s = value, () => team, () => 4,
      (_, _) => (), (r, message) => { sent += r -> message; () }, (_, _) => (), _ => (), (_, _) => ())
    handler.membersChanged(worker, 1, officers.tail)
    handler.membersChanged(worker, 1, officers)
    s.missions.head.activeMembers shouldBe Some(officers.tail)
    sent.collect { case (r, _: HarOfficerMissionEnded) => r } shouldBe Seq(officers.head)
    s = s.copy(observations = officers.tail.map(r => HarOfficerObservation(r, 3, 3, Point2(1, 0), Vector(target))))
    val sample = HarTeamPolicy.sample(s, claim, 3, 0)
    sample.status shouldBe HarSampleStatus.Complete
    sample.observations.size shouldBe 2
    val child = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim,
      initialized = true, activeMembers = officers.tail)
    HarTeamPolicy.progress(child, sample).progress shouldBe 2
  }
  private class Rig extends HarRuntimePort {
    var civil = CivilState(CivilConfig(harRuntime = Some(config.copy(initialMode = HarMode.Violent)))).initialized(100)
    def updateCivil(s: CivilState): Unit = civil = s
    def tick: Long = 4
    def eligible: Boolean = true
    def physicalReady: Boolean = true
    def observation: Option[SpatialObservation] = Some(HarMissionPerceptionSpec.this.observation)
    override def selfRef: CivilEntityRef = citizen
    val queries = mutable.Buffer.empty[CivilEntityRef]
    var resumed = 0
    def query(target: CivilEntityRef, request: HarObserveCivilSignal): Unit = ()
    override def queryPolice(target: CivilEntityRef, request: HarObservePoliceMission): Unit = { queries += target; () }
    def completed(): Unit = resumed += 1
    def report(data: Map[String, Any], label: String): Unit = ()
    val handler = new HarRuntimeHandler(this)
  }
  "HAR mission round" should "restore pending police replies and evaluate only after the whole group has replied" in {
    val r = new Rig
    r.handler.beforeWake()
    r.queries.size shouldBe 3
    r.handler.missionReplied(missions().head)
    r.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(r.civil))
    r.civil.harState.get.lastFrame shouldBe None
    missions().tail.foreach(r.handler.missionReplied)
    r.resumed shouldBe 1
    r.civil.harState.get.mode shouldBe HarMode.Retreat
  }
  it should "suspend rather than fabricate an absent team when mission information is unavailable" in {
    val r = new Rig
    r.handler.beforeWake()
    missions().zipWithIndex.foreach { case (reply, i) =>
      r.handler.missionReplied(if (i == 0) reply.copy(status = HarSampleStatus.Unavailable, capture = None) else reply)
    }
    r.civil.harRuntime.phase shouldBe HarRuntimePhase.Suspended
    r.civil.harRuntime.failure shouldBe Some("PoliceMissionUnavailable")
    r.civil.harState.get.lastFrame shouldBe None
  }
}
