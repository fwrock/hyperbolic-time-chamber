package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.geometry.Point2
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarTeamsSpec extends AnyFlatSpec with Matchers {
  private val team = CivilEntityRef(1000, CivilActorClasses.PoliceTeam)
  private val otherTeam = CivilEntityRef(2000, CivilActorClasses.PoliceTeam)
  private val worker = CivilEntityRef(10001, CivilActorClasses.ArrestTeam)
  private val target = HarDetectedTarget(CivilEntityRef(90, CivilActorClasses.civilian("hybrid")), Point2(0, 0), HarMode.Violent, 5)
  private def members(offset: Long = 0) = (1L to 3L).map(id => HarTeamMember(
    HarTeamInterning.ref(CivilEntityRef(offset + id, CivilActorClasses.police("hybrid"))), Point2(0, 0))).toVector
  private def observations(roster: Vector[HarTeamMember] = members()) = roster.map(m =>
    HarOfficerObservation(m.officer, -1, 100, Point2(0, 0), Vector(target)))
  private def teamState = PoliceTeamState(endTick = 20, registry = CivilEnvironmentRef(500), members = members(),
    captureActorIdBase = 10000, observations = observations())
  private def claim = HarTeamInterning.claim(HarCaptureClaim(team, worker, 1, target, members()))
  private def registry = HarTeamRegistry.register(CivilEnvironmentState(), team, members().map(_.officer))._1

  "HAR registry" should "register a roster once and prevent another team from duplicating a physical member" in {
    val state = registry
    HarTeamRegistry.register(state, team, members().map(_.officer))._2 shouldBe HarRegistryStatus.Granted
    HarTeamRegistry.register(state, otherTeam, members().map(_.officer))._2 shouldBe HarRegistryStatus.Conflict
    HarTeamRegistry.register(state, CivilEntityRef(1, "unrelated"), members().map(_.officer))._2 shouldBe HarRegistryStatus.Invalid
    HarTeamRegistry.register(state, otherTeam, members(10).map(_.officer))._2 shouldBe HarRegistryStatus.Granted
  }

  it should "grant one exclusive target, persist the receipt, and never resurrect a released generation" in {
    val initial = HarTeamRegistry.register(registry, otherTeam, members(10).map(_.officer))._1
    val granted = HarTeamRegistry.claim(initial, team, claim)
    granted._2 shouldBe HarRegistryStatus.Granted
    val second = claim.copy(team = otherTeam, worker = worker.copy(id = 20001), members = members(10))
    val conflict = HarTeamRegistry.claim(granted._1, otherTeam, second)
    conflict._2 shouldBe HarRegistryStatus.Conflict
    HarTeamRegistry.release(conflict._1, otherTeam, claim) shouldBe conflict._1
    val released = HarTeamRegistry.release(conflict._1, worker, claim)
    released.harClaims shouldBe empty
    val restored = JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(released))
    HarTeamRegistry.claim(restored, team, claim)._2 shouldBe HarRegistryStatus.Invalid
    HarTeamRegistry.claim(restored, otherTeam, second)._2 shouldBe HarRegistryStatus.Conflict
    val next = second.copy(generation = 2, worker = second.worker.copy(id = 20002))
    val newer = HarTeamRegistry.claim(restored, otherTeam, next)
    newer._2 shouldBe HarRegistryStatus.Granted
    HarTeamRegistry.release(newer._1, worker, claim) shouldBe newer._1
  }

  it should "reject simultaneous use of an officer and nonviolent or forged claims" in {
    val first = HarTeamRegistry.claim(registry, team, claim)._1
    val next = claim.copy(generation = 2, worker = worker.copy(id = 10002), target = target.copy(target = target.target.copy(id = 91)))
    HarTeamRegistry.claim(first, team, next)._2 shouldBe HarRegistryStatus.Busy
    HarTeamRegistry.claim(registry, team, claim.copy(members = members(10)))._2 shouldBe HarRegistryStatus.Invalid
    HarTeamRegistry.claim(registry, team, claim.copy(target = target.copy(mode = HarMode.Peaceful)))._2 shouldBe HarRegistryStatus.Invalid
  }

  "HAR team policy" should "select the closest violent target and closest free members deterministically" in {
    val far = target.copy(target = target.target.copy(id = 91), position = Point2(10, 0))
    val quiet = target.copy(target = target.target.copy(id = 92), mode = HarMode.Peaceful)
    val state = teamState.copy(observations = observations().map(_.copy(targets = Vector(far, quiet, target))))
    HarTeamPolicy.select(state, 1).get._1 shouldBe target
    HarTeamPolicy.select(state, 1) shouldBe HarTeamPolicy.select(state.copy(members = state.members.reverse, observations = state.observations.reverse), 1)
    HarTeamPolicy.select(state.copy(missions = Vector(HarTeamMission(claim))), 1) shouldBe None
    HarTeamPolicy.select(state.copy(formationReserve = 1), 1) shouldBe None
  }

  it should "separate expired and conflicting observations from an actually lost target" in {
    val expired = teamState.copy(observations = observations().map(_.copy(untilTick = 0)))
    HarTeamPolicy.sample(expired, claim, 1, 7).status shouldBe HarSampleStatus.Unavailable
    val conflicting = teamState.copy(observations = observations().updated(0,
      observations().head.copy(targets = Vector(target.copy(position = Point2(1, 0))))))
    HarTeamPolicy.sample(conflicting, claim, 0, 7).status shouldBe HarSampleStatus.Unavailable
    val lost = teamState.copy(observations = observations().map(_.copy(targets = Vector.empty)))
    HarTeamPolicy.sample(lost, claim, 0, 7).status shouldBe HarSampleStatus.TargetLost
  }

  "HAR cooperative contribution" should "accumulate once per confirmed cycle and use the strict resistance threshold" in {
    val initial = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim)
    val sample = HarTeamPolicy.sample(teamState, claim, 0, 7)
    val first = HarTeamPolicy.progress(initial, sample)
    first.progress shouldBe 3.0
    first.stage shouldBe HarCaptureStage.Active
    HarTeamPolicy.progress(first, sample) shouldBe first
    val restored = JsonUtil.fromJson[ArrestTeamState](JsonUtil.toJson(first))
    val next = HarTeamPolicy.progress(restored, sample.copy(asOfTick = 1))
    next.progress shouldBe 6.0
    next.stage shouldBe HarCaptureStage.Ready
    HarTeamPolicy.progress(initial.copy(progress = 2), sample).stage shouldBe HarCaptureStage.Active
  }

  it should "exclude distant members permanently and never grant contribution outside capture range" in {
    val initial = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim)
    val sample = HarTeamPolicy.sample(teamState, claim, 0, 7)
    val distant = sample.copy(observations = sample.observations.updated(0, sample.observations.head.copy(position = Point2(100, 0))))
    val first = HarTeamPolicy.progress(initial, distant)
    first.activeMembers.size shouldBe 2
    first.progress shouldBe 2
    val returned = HarTeamPolicy.progress(first, sample.copy(asOfTick = 1))
    returned.activeMembers.size shouldBe 2
    returned.progress shouldBe 4
    val targetFar = sample.copy(target = Some(target.copy(position = Point2(5, 0))))
    HarTeamPolicy.progress(initial, targetFar).progress shouldBe 0
  }

  "HAR team handler" should "persist registration, claim and birth obligations until each matching response arrives" in {
    var state = teamState
    var tick = 0L
    val requests = mutable.Buffer.empty[(AnyRef, String)]
    val births = mutable.Buffer.empty[ArrestTeamState]
    val finished = mutable.Buffer.empty[Option[Long]]
    val handler = new HarTeamHandler(() => state, s => state = s, () => team, () => tick,
      (data, key) => { requests += data -> key; () }, (_, _) => (),
      (_, child) => { births += child; () }, at => { finished += at; () }, (_, _) => ())
    handler.onTick()
    state.pending shouldBe Some(HarTeamPending(None))
    finished shouldBe empty
    state = JsonUtil.fromJson[PoliceTeamState](JsonUtil.toJson(state))
    handler.registered(HarRegistryReply(0, 0, HarRegistryStatus.Granted))
    tick = 1
    handler.onTick()
    val pending = state.pending.get.claim.get
    handler.claimed(HarRegistryReply(0, pending.generation, HarRegistryStatus.Granted))
    state.pendingBirth shouldBe Some(pending.worker.id)
    births.size shouldBe 1
    state = JsonUtil.fromJson[PoliceTeamState](JsonUtil.toJson(state))
    handler.born(pending.worker.id)
    state.pendingBirth shouldBe None
    finished.last shouldBe Some(2L)
    handler.ready(worker, 1)
    state.missions.head.ready shouldBe true
    tick = 20
    handler.onTick()
    state.closing shouldBe true
    finished.last shouldBe None
  }
  it should "accept only the member's chronological observations and retain bounded history" in {
    var state = teamState
    var tick = 2L
    val handler = new HarTeamHandler(() => state, s => state = s, () => team, () => tick,
      (_, _) => (), (_, _) => (), (_, _) => (), _ => (), (_, _) => ())
    val observation = observations().head.copy(fromTick = 0)
    handler.observed(otherTeam, observation) shouldBe false
    handler.observed(observation.officer, observation.copy(fromTick = 3)) shouldBe false
    handler.observed(observation.officer, observation) shouldBe true
    handler.observed(observation.officer, observation.copy(position = Point2(1, 0))) shouldBe false
    handler.observed(observation.officer, observation.copy(fromTick = 1)) shouldBe true
    handler.observed(observation.officer, observation.copy(fromTick = 2)) shouldBe true
    state.observations.count(_.officer.key == observation.officer.key) shouldBe 2
    handler.observed(observation.officer, observation) shouldBe false
  }

  it should "require confirmed physical samples at the exact cycle instead of trusting declared officer positions" in {
    val initial = teamState.copy(physicalOrders = true)
    HarTeamPolicy.select(initial, 2) shouldBe None
    val samples = initial.members.map(m => HarOfficerPhysicalSample(m.officer, 1, Point2(4, 0)))
    val physical = initial.copy(physicalSamples = samples)
    HarTeamPolicy.select(physical, 2) should not be empty
    val reply = HarTeamPolicy.sample(physical, claim, 1, 0)
    reply.observations.map(_.position).distinct shouldBe Vector(Point2(4, 0))
    HarTeamPolicy.progress(ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim), reply).progress shouldBe 0
    HarTeamPolicy.sample(physical, claim, 2, 0).status shouldBe HarSampleStatus.Unavailable
  }
  it should "authenticate and bound native motion samples and issue formation orders only inside its active window" in {
    var state = teamState.copy(physicalOrders = true, registered = true, sequence = 10000)
    var tick = 2L
    val sent = mutable.Buffer.empty[AnyRef]
    val finished = mutable.Buffer.empty[Option[Long]]
    val handler = new HarTeamHandler(() => state, s => state = s, () => team, () => tick,
      (_, _) => (), (_, data) => { sent += data; () }, (_, _) => (), at => { finished += at; () }, (_, _) => ())
    val sample = HarOfficerPhysicalSample(state.members.head.officer, tick, Point2(1, 0))
    handler.physicalObserved(otherTeam, sample) shouldBe false
    handler.physicalObserved(sample.officer, sample.copy(tick = 3)) shouldBe false
    handler.physicalObserved(sample.officer, sample) shouldBe true
    handler.physicalObserved(sample.officer, sample.copy(position = Point2(2, 0))) shouldBe false
    tick = 3; handler.physicalObserved(sample.officer, sample.copy(tick = 3)) shouldBe true
    tick = 4; handler.physicalObserved(sample.officer, sample.copy(tick = 4)) shouldBe true
    state.physicalSamples.size shouldBe 2
    handler.onTick()
    sent.count(_.isInstanceOf[HarOfficerOrder]) shouldBe 3
    finished.last shouldBe Some(5L)
    tick = 20; handler.onTick()
    sent.count(_.isInstanceOf[HarOfficerOrder]) shouldBe 3
    finished.last shouldBe None
  }

  "HAR capture handler" should "preserve a pending sample through restore and release a closed mission only once" in {
    var state = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim)
    var tick = 1L
    val queries = mutable.Buffer.empty[HarCaptureSampleRequest]
    val sent = mutable.Buffer.empty[AnyRef]
    val finishes = mutable.Buffer.empty[(Option[Long], Boolean)]
    val handler = new HarCaptureHandler(() => state, s => state = s, () => tick,
      query => { queries += query; () }, (_, data) => { sent += data; () },
      (at, destruct) => { finishes += at -> destruct; () }, (_, _) => ())
    handler.onTick(); handler.onTick()
    queries.size shouldBe 1
    state = JsonUtil.fromJson[ArrestTeamState](JsonUtil.toJson(state))
    handler.sampled(HarTeamPolicy.sample(teamState, claim, 0, 0))
    state.progress shouldBe 3
    finishes.last shouldBe (Some(2L), false)
    tick = 2
    handler.onTick()
    handler.sampled(HarTeamPolicy.sample(teamState, claim, 1, 0))
    state.stage shouldBe HarCaptureStage.Ready
    sent.count(_.isInstanceOf[HarCaptureReady]) shouldBe 1
    tick = 20
    handler.close("cancelled"); handler.close("duplicate")
    sent.count(_.isInstanceOf[HarReleaseTarget]) shouldBe 1
    sent.count(_.isInstanceOf[HarCaptureClosed]) shouldBe 1
    finishes.last shouldBe (None, true)
  }

}
