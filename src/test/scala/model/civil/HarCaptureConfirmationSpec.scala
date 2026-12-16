package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarCaptureConfirmationSpec extends AnyFlatSpec with Matchers {
  private val team = CivilEntityRef(1000, CivilActorClasses.PoliceTeam)
  private val worker = CivilEntityRef(10001, CivilActorClasses.ArrestTeam)
  private val target = CivilEntityRef(90, CivilActorClasses.civilian("hybrid"))
  private val members = Vector(HarTeamMember(CivilEntityRef(1, CivilActorClasses.police("hybrid")), Point2(0, 0)))
  private val claim = HarCaptureClaim(team, worker, 1, HarDetectedTarget(target, Point2(0.5, 0.5), HarMode.Violent, 2), members)
  private val command = HarConfirmCapture(claim, Point2(0.5, 0.5), 4, 3)
  private val held = SpatialActivityHold(SpatialDomainRef(SpatialDomainKind.Node, 10), 1,
    SpatialPlacement(SpatialEntityRef(target.classType, target.id), PedestrianFootprint(Pose2(command.position))))
  private class Rig extends HarCivilCapturePort {
    var civil = CivilState(config = CivilConfig(harCapture = Some(HarCivilCaptureConfig(CivilEnvironmentRef(500)))),
      harState = Some(HarInitialization.initialize(HarConfig(), 90).copy(mode = HarMode.Violent)))
    def updateCivil(s: CivilState): Unit = civil = s
    def selfRef: CivilEntityRef = target
    var tick = 5L
    var hold = Some(held): Option[SpatialActivityHold]
    var available = true
    val requests = mutable.Buffer.empty[AnyRef]
    val releases = mutable.Buffer.empty[SpatialActivityHold]
    val replies = mutable.Buffer.empty[HarCaptureReply]
    val finishes = mutable.Buffer.empty[Boolean]
    def requestRegistry(message: AnyRef, commit: Boolean): Unit = { requests += message; () }
    def release(hold: SpatialActivityHold): Unit = { releases += hold; () }
    def clearHold(): Unit = hold = None
    def reply(route: HarCaptureReplyRoute, reply: HarCaptureReply): Unit = { replies += reply; () }
    def finished(captured: Boolean): Unit = { finishes += captured; () }
    def report(data: Map[String, Any], label: String): Unit = ()
    val handler = new HarCivilCaptureHandler(this)
    def restore(): Unit = civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(civil))
    def authorize(): Unit = handler.registryReplied(HarCaptureRegistryReply(0, 1, false, HarRegistryStatus.Granted))
    def commit(): Unit = handler.registryReplied(HarCaptureRegistryReply(0, 1, true, HarRegistryStatus.Granted))
  }
  "HAR civil capture" should "require a registered worker, fresh frame, violent native state and matching physical position" in {
    val r = new Rig
    r.handler.requested(team, command, 1)
    r.replies.last.result shouldBe HarCaptureResult.Invalid
    r.handler.requested(worker, command.copy(asOfTick = 3), 2)
    r.replies.last.result shouldBe HarCaptureResult.Stale
    r.handler.requested(worker, command.copy(position = Point2(1, 1)), 3)
    r.replies.last.result shouldBe HarCaptureResult.PositionChanged
    r.civil = r.civil.copy(harState = r.civil.harState.map(_.copy(mode = HarMode.Peaceful)))
    r.handler.requested(worker, command, 4)
    r.replies.last.result shouldBe HarCaptureResult.NotViolent
    r.requests shouldBe empty
    r.releases shouldBe empty
  }
  it should "keep the body until domain acknowledgement and confirm only after the registry commit, across restores" in {
    val r = new Rig
    r.handler.requested(worker, command, 10)
    r.handler.requested(worker, command, 11)
    r.requests.size shouldBe 1
    r.hold shouldBe Some(held)
    r.restore(); r.authorize()
    r.releases shouldBe Seq(held)
    r.replies shouldBe empty
    r.restore()
    r.handler.released(SpatialWalkReply(1, 0, SpatialWalkStatus.Cancelled, Some(held.placement), 0, 6))
    r.hold shouldBe None
    r.civil.harCapture.captured shouldBe None
    r.replies shouldBe empty
    r.requests.last shouldBe HarCommitCapture(claim)
    r.restore(); r.commit()
    r.replies.map(_.result) shouldBe Seq(HarCaptureResult.Captured, HarCaptureResult.Captured)
    r.replies.map(_.requestSeq) shouldBe Seq(10L, 11L)
    r.civil.harCapture.captured shouldBe Some(claim)
    r.restore()
    r.tick = 100
    r.handler.requested(worker, command, 12)
    r.replies.last.result shouldBe HarCaptureResult.Captured
    r.releases.size shouldBe 1
  }
  it should "abort the authorization before rejecting failed release and preserve the physical origin" in {
    val r = new Rig
    r.handler.requested(worker, command, 1); r.authorize()
    r.handler.released(SpatialWalkReply(1, 0, SpatialWalkStatus.StaleGeneration, Some(held.placement), 0, 6))
    r.requests.last shouldBe HarAbortCapture(claim)
    r.replies shouldBe empty
    r.hold shouldBe Some(held)
    r.restore(); r.authorize()
    r.replies.last.result shouldBe HarCaptureResult.ReleaseRejected
    r.handler.requested(worker, command, 2)
    r.replies.last.result shouldBe HarCaptureResult.ReleaseRejected
    r.civil.harCapture.captured shouldBe None
  }
  it should "accept a retreating reserved target only with tracking enabled at both ends" in {
    val r = new Rig
    r.civil = r.civil.copy(config = r.civil.config.copy(harCapture = Some(HarCivilCaptureConfig(CivilEnvironmentRef(500), trackModeChanges = true))),
      harState = r.civil.harState.map(_.copy(mode = HarMode.Retreat)))
    r.handler.requested(worker, command, 1)
    r.replies.last.result shouldBe HarCaptureResult.NotViolent
    r.handler.requested(worker, command.copy(trackModeChanges = true), 2)
    r.requests.last shouldBe HarAuthorizeCapture(claim)
    r.authorize()
    r.releases shouldBe Seq(held)
  }
  it should "reject unavailable targets without creating a registry or domain wait" in {
    val r = new Rig
    r.available = false
    r.handler.requested(worker, command, 1)
    r.replies.last.result shouldBe HarCaptureResult.Busy
    r.civil = r.civil.copy(config = CivilConfig())
    r.handler.requested(worker, command, 2)
    r.replies.last.result shouldBe HarCaptureResult.Disabled
    r.requests shouldBe empty
  }
  "HAR capture registry" should "pin an authorized reservation, authenticate commits and block recapture after restore" in {
    val registered = HarTeamRegistry.register(CivilEnvironmentState(), team, members.map(_.officer))._1
    val claimed = HarTeamRegistry.claim(registered, team, claim)._1
    HarTeamRegistry.authorize(claimed, worker, claim)._2 shouldBe HarRegistryStatus.Invalid
    val pinned = HarTeamRegistry.authorize(claimed, target, claim)._1
    HarTeamRegistry.release(pinned, worker, claim) shouldBe pinned
    HarTeamRegistry.commit(pinned, worker, claim)._2 shouldBe HarRegistryStatus.Invalid
    val committed = HarTeamRegistry.commit(pinned, target, claim)._1
    HarTeamRegistry.commit(committed, target, claim)._2 shouldBe HarRegistryStatus.Granted
    val released = HarTeamRegistry.release(committed, worker, claim)
    released.harClaims shouldBe empty
    val restored = JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(released))
    HarTeamRegistry.claim(restored, team, claim.copy(generation = 2))._2 shouldBe HarRegistryStatus.Invalid
    val aborted = HarTeamRegistry.abort(pinned, target, claim)
    HarTeamRegistry.release(aborted, worker, claim).harClaims shouldBe empty
  }
  "HAR worker confirmation" should "keep its reservation while cancellation races with the target's physical release" in {
    var state = ArrestTeamState(1, endTick = 20, registry = CivilEnvironmentRef(500), claim = claim, confirmCaptures = true)
    var tick = 5L
    val sent = mutable.Buffer.empty[AnyRef]
    val confirmations = mutable.Buffer.empty[HarConfirmCapture]
    val handler = new HarCaptureHandler(() => state, s => state = s, () => tick, _ => (),
      (_, msg) => { sent += msg; () }, (_, _) => (), (_, _) => (), c => { confirmations += c; () })
    handler.sampled(HarCaptureSampleReply(0, 1, 4, HarSampleStatus.Complete,
      Vector(HarOfficerObservation(members.head.officer, 4, 4, command.position, Vector(claim.target))), Some(claim.target)))
    state.pendingConfirmation shouldBe false
    state = state.copy(progress = 2)
    handler.sampled(HarCaptureSampleReply(0, 1, 5, HarSampleStatus.Complete,
      Vector(HarOfficerObservation(members.head.officer, 5, 5, command.position, Vector(claim.target))), Some(claim.target)))
    confirmations.size shouldBe 1
    state.pendingConfirmation shouldBe true
    state = JsonUtil.fromJson[ArrestTeamState](JsonUtil.toJson(state))
    tick = 20; handler.close("cancelled")
    state.cancelRequested shouldBe true
    sent.count(_.isInstanceOf[HarReleaseTarget]) shouldBe 0
    handler.confirmed(HarCaptureReply(0, 1, HarCaptureResult.Captured))
    state.stage shouldBe HarCaptureStage.Closed
    sent.count(_.isInstanceOf[HarReleaseTarget]) shouldBe 1
  }
}
