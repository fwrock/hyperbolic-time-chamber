package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

final class HarCaptureHandler(stateFn: () => ArrestTeamState, setFn: ArrestTeamState => Unit, tickFn: () => Long,
  requestFn: HarCaptureSampleRequest => Unit, sendFn: (CivilEntityRef, AnyRef) => Unit,
  finishFn: (Option[Long], Boolean) => Unit, reportFn: (Map[String, Any], String) => Unit,
  confirmFn: HarConfirmCapture => Unit = _ => throw new IllegalStateException("HAR confirmation port unavailable")) {
  def close(reason: String): Unit = {
    val s = stateFn()
    if (s.stage == HarCaptureStage.Closed) return
    if (s.pendingConfirmation) { setFn(s.copy(cancelRequested = true)); return }
    setFn(s.copy(stage = HarCaptureStage.Closed, pendingSample = false))
    sendFn(CivilEntityRef(s.registry.id, CivilActorClasses.Environment, s.registry.actorType), HarReleaseTarget(s.claim))
    sendFn(s.claim.team, HarCaptureClosed(s.claim.generation, reason))
    reportFn(Map("tick" -> tickFn(), "generation" -> s.claim.generation, "reason" -> reason), "har_capture_closed")
    finishFn(None, true)
  }
  def confirmed(reply: HarCaptureReply): Unit = {
    val s = stateFn()
    if (!s.pendingConfirmation || reply.generation != s.claim.generation) return
    setFn(s.copy(pendingConfirmation = false))
    reportFn(Map("tick" -> tickFn(), "generation" -> s.claim.generation,
      "target_id" -> s.claim.target.target.id, "result" -> reply.result.toString),
      if (reply.result == HarCaptureResult.Captured) "har_capture_confirmed" else "har_capture_rejected")
    close(if (reply.result == HarCaptureResult.Captured) "captured" else s"rejected-${reply.result}")
  }
  def onTick(): Unit = {
    val s = stateFn()
    if (tickFn() >= s.endTick) close("window-ended")
    else if (s.stage != HarCaptureStage.Active) finishFn(None, false)
    else if (!s.pendingSample) {
      setFn(s.copy(pendingSample = true))
      requestFn(HarCaptureSampleRequest(s.claim.generation, tickFn() - 1))
    }
  }
  def sampled(reply: HarCaptureSampleReply): Unit = {
    val s = stateFn()
    setFn(s.copy(pendingSample = false))
    if (reply.status == HarSampleStatus.Invalid || reply.status == HarSampleStatus.TargetLost) close(reply.status.toString)
    else if (reply.status == HarSampleStatus.Unavailable) finishFn(Some(Math.addExact(tickFn(), 1)), false)
    else {
      val next = HarTeamPolicy.progress(stateFn(), reply)
      setFn(next)
      val oldMembers = if (s.initialized) s.activeMembers else s.claim.members.map(_.officer)
      if (next.activeMembers.map(_.key).toSet != oldMembers.map(_.key).toSet)
        sendFn(s.claim.team, HarCaptureMembersChanged(s.claim.generation, next.activeMembers))
      reportFn(Map("tick" -> tickFn(), "as_of_tick" -> reply.asOfTick, "generation" -> s.claim.generation,
        "target_id" -> s.claim.target.target.id, "progress" -> next.progress,
        "active_members" -> next.activeMembers.map(_.id)), "har_capture_progress")
      if (next.activeMembers.isEmpty) close("members-left-formation")
      else if (next.stage == HarCaptureStage.Ready) {
        sendFn(s.claim.team, HarCaptureReady(s.claim.generation, next.progress))
        if (next.confirmCaptures) {
          setFn(next.copy(pendingConfirmation = true))
          confirmFn(HarConfirmCapture(next.claim, reply.target.get.position, reply.asOfTick, next.progress, trackModeChanges = next.trackModeChanges))
        }
        finishFn(None, false)
      } else finishFn(Some(Math.addExact(tickFn(), 1)), false)
    }
  }
}
