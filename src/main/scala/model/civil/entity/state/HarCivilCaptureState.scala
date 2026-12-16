package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.walking.SpatialActivityHold

final case class HarCivilCaptureConfig(registry: CivilEnvironmentRef, trackModeChanges: Boolean = false)
enum HarCivilCapturePhase { case Authorizing, Releasing, Committing, Aborting }
final case class HarCaptureReplyRoute(worker: CivilEntityRef, requestSeq: Long)
final case class HarCivilCapturePending(command: HarConfirmCapture, hold: SpatialActivityHold,
  replies: Vector[HarCaptureReplyRoute], phase: HarCivilCapturePhase = HarCivilCapturePhase.Authorizing,
  failure: Option[HarCaptureResult] = None)
final case class HarCivilCaptureReceipt(command: HarConfirmCapture, status: HarCaptureResult)
final case class HarCivilCaptureState(pending: Option[HarCivilCapturePending] = None,
  receipts: Map[String, HarCivilCaptureReceipt] = Map.empty,
  captured: Option[HarCaptureClaim] = None, wakeSuspended: Boolean = false)

object HarCivilCaptureInterning {
  def civil(s: CivilState): CivilState = {
    def social(s: HarSocialSignal) = s.copy(attackTarget = s.attackTarget.map(HarTeamInterning.ref), emotions = s.emotions.map(e => e.copy(officer = e.officer.map(HarTeamInterning.ref))))
    def command(c: HarConfirmCapture) = c.copy(claim = HarTeamInterning.claim(c.claim))
    s.copy(harAttack = s.harAttack.copy(target = s.harAttack.target.map(HarTeamInterning.ref),
      pending = s.harAttack.pending.map(p => p.copy(target = HarTeamInterning.ref(p.target)))),
      harSignalHistory = s.harSignalHistory.map(f => f.copy(social = f.social.map(social))),
      harRuntime = s.harRuntime.copy(attackCandidates = s.harRuntime.attackCandidates.map(c => c.copy(entity = HarTeamInterning.ref(c.entity))), flockNeighbors = s.harRuntime.flockNeighbors.map(n => n.copy(entity = HarTeamInterning.ref(n.entity))),
      pending = s.harRuntime.pending.map(p => p.copy(civilians = p.civilians.map(HarTeamInterning.ref),
        police = p.police.map(HarTeamInterning.ref),
        missions = p.missions.map(r => r.copy(officer = HarTeamInterning.ref(r.officer), capture = r.capture.map(_.interned))),
        replies = p.replies.map(r => r.copy(civilian = HarTeamInterning.ref(r.civilian), social = r.social.map(social))))),
      deferredCaptures = s.harRuntime.deferredCaptures.map(r => r.copy(source = HarTeamInterning.ref(r.source), command = command(r.command)))),
      harCapture = s.harCapture.copy(
      pending = s.harCapture.pending.map(p => p.copy(command = command(p.command),
        replies = p.replies.map(r => r.copy(worker = HarTeamInterning.ref(r.worker))))),
      receipts = s.harCapture.receipts.map { case (key, r) =>
        org.interscity.htc.core.util.str.StringPool.intern(key) -> r.copy(command = command(r.command))
      }, captured = s.harCapture.captured.map(HarTeamInterning.claim)),
      harState = s.harState.map(h => h.copy(policeLiking = h.policeLiking.map(p => p.copy(officer = HarTeamInterning.ref(p.officer))),
        emotions = h.emotions.map(e => e.copy(officer = e.officer.map(HarTeamInterning.ref))),
        lastFrame = h.lastFrame.map(f => f.copy(metPolice = f.metPolice.map(HarTeamInterning.ref),
          events = f.events.map(e => e.copy(officer = e.officer.map(HarTeamInterning.ref))),
          perceivedEmotions = f.perceivedEmotions.map(e => e.copy(officer = e.officer.map(HarTeamInterning.ref))))))))
  }
}
