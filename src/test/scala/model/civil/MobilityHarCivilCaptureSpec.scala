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
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilityHarCivilCaptureSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilityHarCivilCaptureSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val target = CivilEntityRef(90, CivilActorClasses.civilian("mobility"))
  private val worker = CivilEntityRef(10001, CivilActorClasses.ArrestTeam)
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val placement = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(target.classType), 90),
    PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
  private val claim = HarCaptureClaim(CivilEntityRef(1000, CivilActorClasses.PoliceTeam), worker, 1,
    HarDetectedTarget(target, Point2(0.5, 0.5), HarMode.Violent, 2),
    Vector(HarTeamMember(CivilEntityRef(1, CivilActorClasses.police("mobility")), Point2(0.5, 0.5))))
  private val command = HarConfirmCapture(claim, Point2(0.5, 0.5), 4, 3)
  private class Rig {
    val probe = TestProbe()
    val sent = mutable.ArrayBuffer.empty[AnyRef]
    val routes = mutable.ArrayBuffer.empty[(Long, AnyRef)]
    class Citizen extends Civilian(Properties(entityId = "90", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      state = PersonState(civil = Some(CivilState(config = CivilConfig(harCapture = Some(HarCivilCaptureConfig(CivilEnvironmentRef(500)))),
        harState = Some(HarInitialization.initialize(HarConfig(), 90).copy(mode = HarMode.Violent)))),
        spatialActivityHold = Some(SpatialActivityHold(domain, 1, placement)))
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit = { sent += data; routes += ((id, data)); () }
      override protected def report(data: Any, label: String): Unit = ()
      def participate(): Unit = {
        val c = state.civil.get
        state = state.copy(civil = Some(c.copy(phase = ParticipationPhase.Present, status = CivilStatus.Active,
          config = c.config.copy(enabled = true, destinationNodeId = Some(10), environment = Some(CivilEnvironmentRef(600)),
            harRuntime = Some(HarRuntimeConfig(2.3, org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula.Continuous))))),
          cursor = state.cursor.copy(executed = List(org.interscity.htc.model.mobility.entity.state.plan.Activity("civil_participation", 10,
            org.interscity.htc.model.mobility.entity.state.plan.AtTick(100)))))
      }
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def input(data: AnyRef, tick: Long, id: Long, cls: String): Unit = {
        currentTick = tick
        actInteractWith(ActorInteractionEvent(tick, tick, id, cls, "", cls, data = data, resourceId = "test"))
      }
      def wake(): Unit = { currentTick = 6; actSpontaneous(SpontaneousEvent(6, probe.ref)) }
      def snapshot(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val citizen = TestActorRef[Citizen](Props(new Citizen), parent, "90").underlyingActor
    citizen.init()
    def request(): Unit = citizen.input(command, 5, worker.id, worker.classType)
    def registry(commit: Boolean, id: Long = 500): Unit = citizen.input(HarCaptureRegistryReply(0, 1, commit, HarRegistryStatus.Granted),
      if (commit) 6 else 5, id, CivilActorClasses.Environment)
    def release(id: Long = 10, seq: Long = 0): Unit = citizen.input(
      SpatialWalkReply(1, seq, SpatialWalkStatus.Cancelled, Some(placement), 0, 6), 6, id, "mobility.actor.Node")
  }
  "Native HAR capture" should "authenticate registry and domain, restore all obligations, and stop the native plan only after commit" in {
    val r = new Rig
    r.request()
    r.registry(false, 999)
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 0
    r.citizen.snapshot(); r.registry(false)
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 1
    r.citizen.wake()
    r.citizen.data.civil.get.harCapture.wakeSuspended shouldBe true
    r.citizen.snapshot(); r.release(999); r.release(seq = 99)
    r.citizen.data.spatialActivityHold should not be empty
    r.release()
    r.citizen.data.spatialActivityHold shouldBe None
    r.sent.count(_.isInstanceOf[HarCaptureReply]) shouldBe 0
    r.citizen.snapshot(); r.registry(true)
    r.citizen.data.civil.get.harCapture.captured should not be empty
    r.sent.collect { case reply: HarCaptureReply => reply.result } shouldBe Seq(HarCaptureResult.Captured)
    val data = r.citizen.data
    r.release(); r.registry(true)
    r.citizen.data shouldBe data
    r.citizen.wake()
    r.citizen.data.cursor shouldBe data.cursor
    r.request()
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 1
    r.sent.collect { case reply: HarCaptureReply => reply.result } shouldBe Seq(HarCaptureResult.Captured, HarCaptureResult.Captured)
  }
  it should "withdraw urban presence exactly once after capture commit, using the participation environment" in {
    val r = new Rig
    r.citizen.participate()
    r.request(); r.registry(false); r.release()
    r.sent.collect { case p: CivilPresenceChanged => p } shouldBe empty
    r.citizen.snapshot(); r.registry(true)
    val withdrawal = r.sent.collect { case p: CivilPresenceChanged => p }.toVector
    withdrawal shouldBe Vector(CivilPresenceChanged(10, CivilStatus.Active, false, ParticipationPhase.Present, CivilBehaviorKind.Scheduled))
    r.routes.collect { case (id, _: CivilPresenceChanged) => id }.toVector shouldBe Vector(600L)
    r.registry(true); r.request()
    r.sent.count(_.isInstanceOf[CivilPresenceChanged]) shouldBe 1
    val member = target.key
    val old = org.interscity.htc.model.civil.support.CivilNeighborhood.updated(CivilEnvironmentState(), member,
      CivilPresence(0, 10, CivilStatus.Active, true, ParticipationPhase.Present))
    val changed = org.interscity.htc.model.civil.support.CivilNeighborhood.updated(old, member,
      CivilPresence(6, withdrawal.head.nodeId, withdrawal.head.status, withdrawal.head.stationary, withdrawal.head.phase))
    val rule = CivilRoadRule("urban", List(10L), List(CivilRoadTarget(20L)), activationCount = 1, clearanceCount = 0)
    org.interscity.htc.model.civil.support.CivilRoadCoupling.count(changed, rule, 6) shouldBe 1
    org.interscity.htc.model.civil.support.CivilRoadCoupling.count(changed, rule, 7) shouldBe 0
    var env = changed.copy(protestCoupling = Some(CivilProtestConfig(List(CivilProtestLink(20, List(10L))), intervalTicks = 1)))
    val counts = mutable.ArrayBuffer.empty[Int]
    val coupling = new org.interscity.htc.model.civil.support.CivilProtestCoupling(() => env, s => env = s,
      (_, message) => { counts += message.count; () })
    coupling.onTick(6); coupling.onTick(7)
    counts.toVector shouldBe Vector(1, 0)
  }
  it should "reply to a denied registry authorization without releasing the body" in {
    val r = new Rig
    r.request()
    r.citizen.input(HarCaptureRegistryReply(0, 1, false, HarRegistryStatus.Invalid), 5, 500, CivilActorClasses.Environment)
    r.citizen.data.spatialActivityHold should not be empty
    r.citizen.data.civil.get.harCapture.pending shouldBe None
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 0
    r.sent.collect { case reply: HarCaptureReply => reply.result } shouldBe Seq(HarCaptureResult.Invalid)
  }
}
