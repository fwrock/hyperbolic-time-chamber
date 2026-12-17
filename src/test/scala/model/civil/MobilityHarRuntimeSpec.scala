package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.coupling.mobility.mobility.Civilian
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilityHarRuntimeSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilityHarRuntimeSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:har-runtime", SpatialGrid(Point2(0, 0), 1),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 8, 3)))))
  private val spatialConfig = SpatialLinkConfig("har-runtime", SpatialTopologyResources.sha256(topology.definition))
  private val selfRef = CivilEntityRef(100, CivilActorClasses.civilian("mobility"))
  private val peer = selfRef.copy(id = 90)
  private val body = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(selfRef.classType), 100),
    PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
  private val peerBody = body.copy(entity = body.entity.copy(id = 90), footprint = PedestrianFootprint(Pose2(Point2(1.5, 0.5))))
  private val profile = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, startTick = 4, endTick = 20,
    individual = HarConfig(grievance = Some(1), riskAversion = Some(0), violenceThreshold = 0.2))
  private class Rig(missionPerception: Boolean = false, retreat: Boolean = false, surround: Boolean = false, otherArrest: Boolean = false, flocking: Boolean = false, contagion: Boolean = false, attack: Boolean = false, useObservationOrigin: Boolean = false) {
    val probe = TestProbe()
    val sent = mutable.ArrayBuffer.empty[AnyRef]
    val reports = mutable.ArrayBuffer.empty[String]
    var next: Option[Long] = None
    class Citizen extends Civilian(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      state = PersonState(originalPlan = List(Activity("home", 10, AtTick(25)), Activity("work", 10, AtTick(50))),
        civil = Some(CivilState(CivilConfig(harRuntime = Some(profile.copy(captureTeamPerception = missionPerception,
          initialMode = if (otherArrest || attack) HarMode.Violent else if (retreat || surround) HarMode.Retreat else HarMode.Peaceful,
          individual = if (flocking || contagion) profile.individual.copy(grievance = Some(0), riskAversion = Some(0)) else if (otherArrest) profile.individual.copy(grievance = Some(0), riskAversion = Some(1)) else if (retreat) profile.individual.copy(grievance = Some(0), riskAversion = Some(1), initialEnergy = 1.5) else profile.individual,
          flocking = Option.when(flocking)(HarFlockingConfig(0.25, 3, 0.5, 0, 1, 0)),
          contagion = Option.when(contagion)(HarContagionConfig(0.5, 0.5, 0.25)),
          attack = Option.when(attack)(HarAttackConfig(if (useObservationOrigin) 0.5 else 2.25, 1, 0.25)),
          retreat = Option.when(retreat)(HarRetreatConfig(0.25)),
          surround = Option.when(surround)(HarSurroundConfig(1)), otherArrestPerception = otherArrest)), harPerception = Some(HarCivilPerceptionConfig(2)),
          harCapture = Some(HarCivilCaptureConfig(CivilEnvironmentRef(500), trackModeChanges = missionPerception))))),
        spatialActivityHold = Some(SpatialActivityHold(domain, 1, if (useObservationOrigin) body.copy(footprint = PedestrianFootprint(Pose2(Point2(0.75, 0.5)))) else body)),
        spatialVision = Some(SpatialVisionConfig(spatialConfig, 3)),
        scheduleAlreadyTruncated = true)
      override protected def perceptionTopology(c: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit = sent += data
      override protected def report(data: Any, label: String): Unit = reports += label
      override protected def onFinishSpontaneous(at: Option[Long], destruct: Boolean): Unit = { next = at; super.onFinishSpontaneous(at, destruct) }
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def wake(at: Long): Unit = { currentTick = at; actSpontaneous(SpontaneousEvent(at, probe.ref)) }
      def input(data: AnyRef, id: Long, cls: String, at: Long = 4): Unit = {
        currentTick = at
        actInteractWith(ActorInteractionEvent(at, at, id, cls, "", cls, data = data, resourceId = "test"))
      }
      def finishPlan(): Unit = { currentTick = 25; retainAfterPlanFinished(); () }
      def snapshot(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val citizen = TestActorRef[Citizen](Props(new Citizen), parent, "100").underlyingActor
    citizen.init()
    def observe(at: Long): Unit = {
      citizen.wake(at)
      val query = sent.collect { case q: SpatialDomainObservationRequest => q }.last
      citizen.input(SpatialDomainObservationReply(query.observationId, 0, domain, at - 1, SpatialObservationStatus.Complete,
        Vector(body, if (surround) peerBody.copy(footprint = PedestrianFootprint(Pose2(Point2(1.5, 1.5)))) else peerBody) ++ (if (missionPerception || retreat || surround || otherArrest || attack) Vector(SpatialPlacement(
          SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.police("mobility")), 1),
          PedestrianFootprint(Pose2(Point2(if (surround) 1.5 else 2.5, 0.5))))) else Vector.empty)), 10, "mobility.actor.Node", at)
    }
    def answer(id: Long = 90, seq: Long = 0, at: Long = 4, status: HarCivilSignalStatus = HarCivilSignalStatus.Complete): Unit =
      citizen.input(HarCivilSignalReply(seq, at - 1, peer, status, Some(HarMode.Peaceful), Some(2), Some(HarSocialSignal(
        emotions = if (contagion) Vector(HarEmotionSignal("peer-fear", HarEmotionKind.FearConfirmed)) else Vector.empty,
        charisma = Some(0.5)))), id, peer.classType, at)
    observe(3)
  }
  "Native HAR runtime actor" should "restore a pending evaluation, authenticate replies, and resume the original activity without advancing its deadline" in {
    val r = new Rig
    r.next shouldBe Some(4L)
    r.observe(4)
    r.citizen.data.civil.get.harRuntime.pending should not be empty
    val cursor = r.citizen.data.cursor
    r.citizen.snapshot()
    r.answer(id = 99); r.answer(seq = 99)
    r.citizen.data.civil.get.harState.get.lastFrame shouldBe None
    r.answer()
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Violent
    r.citizen.data.cursor shouldBe cursor
    r.next shouldBe Some(5L)
    r.answer()
    r.reports.count(_ == "har_runtime_step") shouldBe 1
    r.observe(5); r.answer(at = 5, status = HarCivilSignalStatus.Unavailable)
    r.citizen.data.civil.get.harRuntime.phase shouldBe HarRuntimePhase.Suspended
    r.next shouldBe Some(25L)
    r.citizen.data.cursor shouldBe cursor
  }
  it should "restore a physical flock movement and leave energy and retreat memory unchanged" in {
    val r = new Rig(flocking = true)
    r.observe(4); r.answer()
    val p = r.citizen.data.civil.get.harRetreat.pending.get
    p.kind shouldBe HarLocalMotionKind.Flock
    p.target shouldBe Point2(0.75, 0.5)
    r.citizen.snapshot()
    val moved = body.copy(footprint = PedestrianFootprint(Pose2(p.target)), revision = 1)
    val reply = SpatialHoldMoveReply(1, p.motionId, 0, SpatialWalkStatus.Holding, Some(moved), 0.25, 5)
    r.citizen.input(reply, 999, "mobility.actor.Node", 5)
    r.citizen.data.civil.get.harRetreat.pending should not be empty
    r.citizen.input(reply, 10, "mobility.actor.Node", 5)
    r.citizen.data.totalDistanceTraveled shouldBe 0.25
    r.citizen.data.civil.get.harState.get.energy shouldBe 300
    r.citizen.data.civil.get.harState.get.beliefs.triedRetreat shouldBe false
    r.citizen.data.civil.get.harRetreat.lastReceipt.get.displacement shouldBe Point2(0.25, 0)
    r.citizen.input(reply, 10, "mobility.actor.Node", 5)
    r.reports.count(_ == "har_flock_result") shouldBe 1
  }
  it should "apply confirmed fear from a visible prior-cycle peer without a police contact" in {
    val r = new Rig(contagion = true)
    r.observe(4); r.citizen.snapshot(); r.answer()
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Retreat
    r.citizen.data.civil.get.harState.get.policeLiking shouldBe empty
    r.citizen.data.civil.get.harState.get.lastFrame.get.perceivedEmotions.size shouldBe 1
    r.answer()
    r.reports.count(_ == "har_runtime_step") shouldBe 1
  }
  it should "restore a pending physical attack and authenticate its receipt before spending energy" in {
    val r = new Rig(attack = true)
    r.observe(4); r.answer()
    val p = r.citizen.data.civil.get.harAttack.pending.get
    p.target.id shouldBe 1
    r.citizen.snapshot()
    val result = HarPhysicalAttackReply(0, p.command.sequence, 3, HarAttackResult.Hit)
    r.citizen.input(result, 999, CivilActorClasses.police("mobility"))
    r.citizen.data.civil.get.harState.get.energy shouldBe 300
    r.citizen.input(result.copy(requestSeq = 99), 1, CivilActorClasses.police("mobility"))
    r.citizen.data.civil.get.harState.get.energy shouldBe 300
    r.citizen.input(result, 1, CivilActorClasses.police("mobility"))
    r.citizen.data.civil.get.harState.get.energy shouldBe 299
    r.citizen.data.civil.get.harAttack.pending shouldBe None
    r.citizen.input(result, 1, CivilActorClasses.police("mobility"))
    r.reports.count(_ == "har_attack_result") shouldBe 1
    r.sent.count(_.isInstanceOf[HarPhysicalAttack]) shouldBe 1
  }
  it should "select the attack origin from the as-of observation instead of the post-move body" in {
    val moved = new Rig(attack = true, useObservationOrigin = true)
    moved.observe(3); moved.observe(4); moved.answer(at = 4)
    moved.sent.collect { case a: HarPhysicalAttack => a } shouldBe empty
    val fresh = new Rig(attack = true)
    fresh.observe(3); fresh.observe(4); fresh.answer(at = 4)
    fresh.sent.collect { case a: HarPhysicalAttack => a }.size shouldBe 1
  }
  it should "restore both visible peer and mission replies before applying the other-capture belief" in {
    val r = new Rig(otherArrest = true)
    r.observe(4)
    r.citizen.snapshot(); r.answer()
    r.citizen.data.civil.get.harState.get.lastFrame shouldBe None
    val officer = CivilEntityRef(1, CivilActorClasses.police("mobility"))
    val mission = HarCaptureAssignment(CivilEntityRef(10001, CivilActorClasses.ArrestTeam), 1, peer)
    val reply = HarPoliceMissionReply(0, 3, officer, HarSampleStatus.Complete, Some(mission))
    r.citizen.snapshot()
    r.citizen.input(reply, 999, officer.classType)
    r.citizen.data.civil.get.harState.get.lastFrame shouldBe None
    r.citizen.input(reply, 1, officer.classType)
    r.citizen.data.civil.get.harState.get.beliefs.arrestOtherAround shouldBe true
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Peaceful
    r.citizen.input(reply, 1, officer.classType)
    r.reports.count(_ == "har_runtime_step") shouldBe 1
  }
  it should "feed geometry and visible police into the surrounded belief after restoring a pending cycle" in {
    val r = new Rig(surround = true)
    r.observe(4)
    r.citizen.snapshot(); r.answer()
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Violent
    r.citizen.data.civil.get.harState.get.beliefs.surrounded shouldBe true
    r.citizen.data.civil.get.harState.get.lastFrame.get.events.count(_.kind == HarEventKind.Surrounded) shouldBe 1
    r.answer()
    r.reports.count(_ == "har_runtime_step") shouldBe 1
  }
  it should "restore a pending retreat, authenticate the domain result and observe the preceding position after movement" in {
    val r = new Rig(retreat = true)
    r.observe(4); r.answer()
    r.citizen.data.civil.get.harRetreat.pending should not be empty
    val pending = r.citizen.data.civil.get.harRetreat.pending.get
    r.citizen.snapshot()
    val moved = body.copy(footprint = PedestrianFootprint(Pose2(Point2(0.25, 0.5))), revision = 1)
    val reply = SpatialHoldMoveReply(1, pending.motionId, 0, SpatialWalkStatus.Holding, Some(moved), 0.25, 5)
    r.citizen.input(reply, 999, "mobility.actor.Node", 5)
    r.citizen.data.civil.get.harRetreat.pending should not be empty
    r.citizen.input(reply, 10, "mobility.actor.Node", 5)
    r.citizen.data.totalDistanceTraveled shouldBe 0.25
    r.citizen.data.civil.get.harState.get.energy shouldBe 0.5
    val query = r.sent.collect { case q: SpatialDomainObservationRequest => q }.last
    query.asOfTick shouldBe 4
    query.origin shouldBe Point2(0.5, 0.5)
    r.citizen.input(reply, 10, "mobility.actor.Node", 5)
    r.citizen.data.totalDistanceTraveled shouldBe 0.25
    r.citizen.data.civil.get.harState.get.energy shouldBe 0.5
  }
  it should "restore and authenticate mission replies before applying direct capture fear" in {
    val r = new Rig(missionPerception = true)
    val officer = CivilEntityRef(1, CivilActorClasses.police("mobility"))
    def reply(at: Long, capture: Option[HarCaptureAssignment], source: Long = 1, seq: Long = 0): Unit =
      r.citizen.input(HarPoliceMissionReply(seq, at - 1, officer, HarSampleStatus.Complete, capture), source, officer.classType, at)
    r.observe(4); r.answer()
    r.citizen.data.civil.get.harState.get.lastFrame shouldBe None
    r.citizen.snapshot()
    reply(4, None, source = 999); reply(4, None, seq = 99)
    r.citizen.data.civil.get.harState.get.lastFrame shouldBe None
    reply(4, None)
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Violent
    r.observe(5); r.answer(at = 5)
    val assignment = HarCaptureAssignment(CivilEntityRef(10001, CivilActorClasses.ArrestTeam), 1, selfRef)
    r.citizen.snapshot(); reply(5, Some(assignment))
    r.citizen.data.civil.get.harState.get.mode shouldBe HarMode.Retreat
    reply(5, Some(assignment))
    r.reports.count(_ == "har_runtime_step") shouldBe 2
  }
  it should "release the physical hold after plan completion and retain a passive previous-tick signal responder" in {
    val r = new Rig
    r.citizen.finishPlan()
    r.citizen.data.spatialActivityHold shouldBe None
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 1
    r.citizen.input(HarObserveCivilSignal(25), 201, CivilActorClasses.police("mobility"), 26)
    r.sent.collect { case reply: HarCivilSignalReply => reply.status }.last shouldBe HarCivilSignalStatus.NotHar
  }
  it should "retain a capture request during evaluation and decide it after the current HAR mode is confirmed" in {
    val r = new Rig
    r.observe(4)
    val worker = CivilEntityRef(10001, CivilActorClasses.ArrestTeam)
    val claim = HarCaptureClaim(CivilEntityRef(1000, CivilActorClasses.PoliceTeam), worker, 1,
      HarDetectedTarget(selfRef, Point2(0.5, 0.5), HarMode.Violent, 2),
      Vector(HarTeamMember(CivilEntityRef(1, CivilActorClasses.police("mobility")), Point2(0.5, 0.5))))
    r.citizen.input(HarConfirmCapture(claim, Point2(0.5, 0.5), 3, 3), worker.id, worker.classType)
    r.citizen.data.civil.get.harRuntime.deferredCaptures.size shouldBe 1
    r.sent.count(_.isInstanceOf[HarAuthorizeCapture]) shouldBe 0
    r.citizen.snapshot(); r.answer()
    r.citizen.data.civil.get.harRuntime.deferredCaptures shouldBe empty
    r.citizen.data.civil.get.harCapture.pending should not be empty
    r.sent.count(_.isInstanceOf[HarAuthorizeCapture]) shouldBe 1
    r.next shouldBe None
  }
}
