package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.walking.*

trait HarCivilCapturePort {
  def civil: CivilState
  def updateCivil(s: CivilState): Unit
  def selfRef: CivilEntityRef
  def tick: Long
  def hold: Option[SpatialActivityHold]
  def available: Boolean
  def requestRegistry(message: AnyRef, commit: Boolean): Unit
  def release(hold: SpatialActivityHold): Unit
  def clearHold(): Unit
  def reply(route: HarCaptureReplyRoute, reply: HarCaptureReply): Unit
  def finished(captured: Boolean): Unit
  def report(data: Map[String, Any], label: String): Unit
}

final class HarCivilCaptureHandler(port: HarCivilCapturePort) {
  private def set(s: HarCivilCaptureState): Unit = port.updateCivil(port.civil.copy(harCapture = s))
  private def outcome(route: HarCaptureReplyRoute, command: HarConfirmCapture, result: HarCaptureResult): Unit =
    port.reply(route, HarCaptureReply(route.requestSeq, command.claim.generation, result))
  def requested(rawSource: CivilEntityRef, raw: HarConfirmCapture, seq: Long): Unit = {
    val source = HarTeamInterning.ref(rawSource)
    val command = raw.copy(claim = HarTeamInterning.claim(raw.claim))
    val s = port.civil.harCapture
    val route = HarCaptureReplyRoute(source, seq)
    def reject(result: HarCaptureResult): Unit = outcome(route, command, result)
    if (source.key != command.claim.worker.key || source.classType != CivilActorClasses.ArrestTeam ||
        command.claim.target.target.key != HarTeamInterning.ref(port.selfRef).key) { reject(HarCaptureResult.Invalid); return }
    s.receipts.get(command.claim.team.key).filter(_.command.claim.generation >= command.claim.generation) match {
      case Some(receipt) =>
        reject(if (receipt.command == command) receipt.status else HarCaptureResult.Stale)
        return
      case None => ()
    }
    if (s.captured.nonEmpty) { reject(HarCaptureResult.Stale); return }
    s.pending match {
      case Some(p) if p.command == command && p.replies.contains(route) => return
      case Some(p) if p.command == command && p.replies.size < 8 =>
        set(s.copy(pending = Some(p.copy(replies = p.replies :+ route)))); return
      case Some(_) => reject(HarCaptureResult.Busy); return
      case None => ()
    }
    if (port.civil.config.harCapture.isEmpty) { reject(HarCaptureResult.Disabled); return }
    if (command.asOfTick != port.tick - 1) { reject(HarCaptureResult.Stale); return }
    if (!port.available || port.hold.isEmpty) { reject(HarCaptureResult.Busy); return }
    val follow = command.trackModeChanges && port.civil.config.harCapture.exists(_.trackModeChanges)
    if (!port.civil.harState.exists(h => follow || h.mode == HarMode.Violent)) { reject(HarCaptureResult.NotViolent); return }
    if (port.hold.get.placement.footprint.pose.position != command.position) { reject(HarCaptureResult.PositionChanged); return }
    set(s.copy(pending = Some(HarCivilCapturePending(command, port.hold.get, Vector(route)))))
    port.requestRegistry(HarAuthorizeCapture(command.claim), false)
  }
  private def finish(result: HarCaptureResult, remember: Boolean): Unit = {
    val s = port.civil.harCapture; val p = s.pending.get
    val captured = result == HarCaptureResult.Captured
    val receipts = if (remember) s.receipts.updated(p.command.claim.team.key, HarCivilCaptureReceipt(p.command, result)) else s.receipts
    set(s.copy(pending = None, receipts = receipts, captured = if (captured) Some(p.command.claim) else s.captured))
    p.replies.foreach(outcome(_, p.command, result))
    if (captured) port.report(Map("tick" -> port.tick, "team_id" -> p.command.claim.team.id,
      "worker_id" -> p.command.claim.worker.id, "generation" -> p.command.claim.generation), "har_civil_captured")
    port.finished(captured)
  }
  def registryReplied(reply: HarCaptureRegistryReply): Unit = {
    val p = port.civil.harCapture.pending.get
    p.phase match {
      case HarCivilCapturePhase.Authorizing =>
        if (reply.status != HarRegistryStatus.Granted) finish(HarCaptureResult.Invalid, false)
        else if (!port.available || !port.hold.contains(p.hold) ||
            !port.civil.harState.exists(h => (p.command.trackModeChanges && port.civil.config.harCapture.exists(_.trackModeChanges)) ||
              h.mode == HarMode.Violent)) abort(HarCaptureResult.Busy)
        else {
          set(port.civil.harCapture.copy(pending = Some(p.copy(phase = HarCivilCapturePhase.Releasing))))
          port.release(p.hold)
        }
      case HarCivilCapturePhase.Committing =>
        require(reply.status == HarRegistryStatus.Granted, "authorized HAR capture commit rejected after physical release")
        finish(HarCaptureResult.Captured, true)
      case HarCivilCapturePhase.Aborting =>
        require(reply.status == HarRegistryStatus.Granted, "HAR capture authorization could not be released")
        finish(p.failure.get, true)
      case _ => ()
    }
  }
  private def abort(reason: HarCaptureResult): Unit = {
    val p = port.civil.harCapture.pending.get
    set(port.civil.harCapture.copy(pending = Some(p.copy(phase = HarCivilCapturePhase.Aborting, failure = Some(reason)))))
    port.requestRegistry(HarAbortCapture(p.command.claim), false)
  }
  def released(reply: SpatialWalkReply): Unit = {
    val p = port.civil.harCapture.pending.get
    if (reply.status != SpatialWalkStatus.Cancelled) abort(HarCaptureResult.ReleaseRejected)
    else {
      port.clearHold()
      set(port.civil.harCapture.copy(pending = Some(p.copy(phase = HarCivilCapturePhase.Committing))))
      port.requestRegistry(HarCommitCapture(p.command.claim), true)
    }
  }
}
