package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

object HarCivilSignals {
  def refresh(s: CivilState, tick: Long): CivilState = {
    if (s.config.harPerception.isEmpty && s.harSignalHistory.isEmpty) return s
    val frame = if (s.harCapture.captured.nonEmpty) HarCivilSignalFrame(tick, HarCivilSignalStatus.Removed)
      else if (s.harSignalPlanEnded.nonEmpty) HarCivilSignalFrame(tick, HarCivilSignalStatus.NotHar)
      else if (s.config.harRuntime.nonEmpty && s.harRuntime.phase == HarRuntimePhase.Suspended)
        HarCivilSignalFrame(tick, HarCivilSignalStatus.Unavailable)
      else if (s.config.harRuntime.nonEmpty && s.harRuntime.phase == HarRuntimePhase.Completed)
        HarCivilSignalFrame(tick, HarCivilSignalStatus.NotHar)
      else s.config.harPerception match {
        case None => HarCivilSignalFrame(tick, HarCivilSignalStatus.NotHar)
        case Some(c) => s.harState.fold(HarCivilSignalFrame(tick, HarCivilSignalStatus.Unavailable))(h =>
          HarCivilSignalFrame(tick, HarCivilSignalStatus.Complete, Some(h.mode), Some(c.resistance), s.config.harRuntime.filter(_ => h.emotions.size <= 256).map { runtime =>
            val velocity = s.harRetreat.lastReceipt.filter(_.tick == tick).map(_.displacement).getOrElse(
              org.interscity.htc.model.spatial.geometry.Point2(0, 0))
            HarSocialSignal(velocity, h.emotions, runtime.contagion.map(_.charisma),
              Option.when(h.mode == org.interscity.htc.model.civil.behavior.har.HarMode.Violent && h.energy > 0 &&
                s.harAttack.lastAttemptTick == tick)(s.harAttack.target).flatten)
          }))
      }
    s.harSignalHistory.headOption match {
      case Some(old) if old.copy(fromTick = tick) == frame => s
      case Some(old) =>
        require(tick >= old.fromTick, "HAR signal history went into the past")
        s.copy(harSignalHistory = (frame +: s.harSignalHistory.filterNot(_.fromTick == tick)).take(2))
      case None => s.copy(harSignalHistory = Vector(frame))
    }
  }
  def reply(s: CivilState, self: CivilEntityRef, source: CivilEntityRef, query: HarObserveCivilSignal,
    seq: Long, tick: Long): HarCivilSignalReply = {
    if (!CivilActorClasses.isMobileCivil(source.classType) || query.asOfTick < 0 || query.asOfTick != tick - 1)
      HarCivilSignalReply(seq, query.asOfTick, self, HarCivilSignalStatus.Invalid)
    else if (s.config.harPerception.isEmpty && s.harSignalHistory.isEmpty)
      HarCivilSignalReply(seq, query.asOfTick, self, HarCivilSignalStatus.NotHar)
    else s.harSignalHistory.find(_.fromTick <= query.asOfTick).fold(
      HarCivilSignalReply(seq, query.asOfTick, self, HarCivilSignalStatus.Unavailable))(f =>
      HarCivilSignalReply(seq, query.asOfTick, self, f.status, f.mode, f.resistance, f.social))
  }
}
