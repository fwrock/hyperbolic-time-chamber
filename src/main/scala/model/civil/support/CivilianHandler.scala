package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.behavior.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinBehavior
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.DetainCivilian

/** Owns no mutable progress: the port stores every decision and wake in actor state. */
final class CivilianHandler(port: CivilMobilityPort) {
  private def after(delta: Long): Long = Math.addExact(port.tick, delta)
  private def isEpstein: Boolean = port.civil.config.behavior == CivilBehaviorKind.Epstein
  private def stationary: Boolean = Set(ParticipationPhase.Routine, ParticipationPhase.Present,
    ParticipationPhase.Completed).contains(port.civil.phase)

  def detain(command: DetainCivilian): CivilArrestOutcome = {
    val c = port.civil
    def rejected(reason: CivilArrestReason) = CivilArrestOutcome(Some(command.arrestId), reason = reason)
    if (c.lastReleasedArrestId.contains(command.arrestId)) return rejected(CivilArrestReason.StaleRequest)
    c.detention match {
      case Some(held) if held.arrestId == command.arrestId =>
        return CivilArrestOutcome(Some(command.arrestId), accepted = true, reason = CivilArrestReason.Accepted,
          releaseTick = Some(held.releaseTick))
      case Some(_) => return rejected(CivilArrestReason.AlreadyDetained)
      case None => ()
    }
    if (!c.config.enabled || !c.config.detention.enabled) return rejected(CivilArrestReason.Disabled)
    if (command.durationTicks <= 0 || command.durationTicks > c.config.detention.maximumDurationTicks || command.arrestId.isEmpty)
      return rejected(CivilArrestReason.DurationOutOfRange)
    if (port.nodeId != Some(command.nodeId)) return rejected(CivilArrestReason.WrongLocation)
    if (!port.canDetain || !stationary || c.status != CivilStatus.Active || c.routineResumePending)
      return rejected(CivilArrestReason.NotStationaryActive)
    val release = scala.util.Try(after(command.durationTicks)).toOption
    if (release.isEmpty) return rejected(CivilArrestReason.DurationOutOfRange)
    port.cancelCivilPerception()
    port.updateCivil(port.civil.copy(status = CivilStatus.Detained, pendingPerception = None,
      detention = Some(CivilDetention(command.arrestId, command.nodeId, port.tick, release.get,
        c.mobilityWakeTick, c.presentUntilTick))))
    port.publishPresence(stationary = true)
    port.report(Map("tick" -> port.tick, "arrest_id" -> command.arrestId, "node_id" -> command.nodeId,
      "release_tick" -> release.get), "civil_detained")
    port.scheduleCivilWake(release.get)
    CivilArrestOutcome(Some(command.arrestId), accepted = true, reason = CivilArrestReason.Accepted, releaseTick = release)
  }

  private def releaseCustody(): Unit = {
    val c = port.civil
    val held = c.detention.get
    val shift = if (c.config.detention.activityClock == CivilDetentionClock.PauseActivity) port.tick - held.beganTick else 0L
    val wake = held.activityWakeTick.map(t => Math.addExact(t, shift)).map(math.max(_, after(1)))
    val end = if (c.config.detention.releasePolicy == CivilReleasePolicy.ReturnToRoutine && c.phase == ParticipationPhase.Present)
      Some(port.tick) else held.participationEndTick.map(t => Math.addExact(t, shift))
    port.updateCivil(c.copy(status = CivilStatus.Inactive, detention = None, lastReleasedArrestId = Some(held.arrestId),
      mobilityWakeTick = wake.orElse(Some(after(1))), presentUntilTick = end, nextEvaluationTick = Some(port.tick)))
    port.publishPresence(stationary = true)
    port.notifyCustodyReleased(held.arrestId)
    port.report(Map("tick" -> port.tick, "arrest_id" -> held.arrestId, "node_id" -> held.nodeId), "civil_released")
  }

  private def socialStatus(status: CivilStatus): Unit = {
    if (port.civil.status != status) {
      port.updateCivil(port.civil.copy(status = status))
      port.report(Map("tick" -> port.tick, "social_status" -> status.toString,
        "node_id" -> port.nodeId.get), "civil_social_state_changed")
      port.publishPresence(stationary)
    }
  }

  private def transition(phase: ParticipationPhase, status: CivilStatus): Unit = {
    val previous = port.civil.phase
    port.updateCivil(port.civil.copy(phase = phase, status = status))
    port.report(Map("tick" -> port.tick, "previous_phase" -> previous.toString,
      "phase" -> phase.toString, "social_status" -> status.toString,
      "node_id" -> port.nodeId.getOrElse(0L)), "civil_transition")
    port.publishPresence(stationary)
  }

  private def startReturn(): Long = {
    if (port.returnToRoutine()) {
      transition(ParticipationPhase.Returning, if (isEpstein) port.civil.status else CivilStatus.Inactive)
      port.updateCivil(port.civil.copy(mobilityWakeTick = Some(after(1))))
      after(1)
    } else {
      val next = after(port.civil.config.evaluationIntervalTicks)
      port.report(Map("tick" -> port.tick), "civil_return_unavailable")
      port.updateCivil(port.civil.copy(presentUntilTick = Some(port.tick), mobilityWakeTick = Some(next)))
      next
    }
  }

  private def evaluate(neighborhood: Option[CivilNeighborhoodObservation] = None): Option[Long] = {
    val c = port.civil
    val config = c.config
    if (!config.enabled || !port.canChangeActivity || port.nodeId.isEmpty ||
        port.tick < config.evaluationStartTick || port.tick >= config.evaluationEndTick ||
        c.nextEvaluationTick.exists(_ > port.tick)) return None

    if (isEpstein && neighborhood.isEmpty) {
      port.requestObservation()
      return None
    }
    val remaining = config.evaluationEndTick - port.tick
    val next = Some(after(math.min(config.evaluationIntervalTicks, remaining)))
    port.updateCivil(c.copy(nextEvaluationTick = next, lastNeighborhood = neighborhood.orElse(c.lastNeighborhood)))
    port.report(Map("tick" -> port.tick, "node_id" -> port.nodeId.get,
      "behavior" -> config.behavior.toString), "civil_evaluation")
    if (isEpstein) {
      val assessed = EpsteinBehavior.assess(config.epstein, c.epsteinTraits.get, neighborhood.get)
      port.updateCivil(port.civil.copy(lastEpsteinEvaluation = Some(assessed)))
      socialStatus(if (assessed.active) CivilStatus.Active else CivilStatus.Inactive)
      port.report(Map("tick" -> port.tick, "grievance" -> assessed.grievance,
        "arrest_probability" -> assessed.arrestProbability, "net_risk" -> assessed.netRisk,
        "active" -> assessed.active, "other_active_citizens" -> neighborhood.get.otherActiveCitizens,
        "police" -> neighborhood.get.police, "legitimacy" -> neighborhood.get.legitimacy,
        "observation_tick" -> neighborhood.get.tick), "civil_epstein_decision")
    }
    CivilBehavior.forKind(config.behavior).evaluate(port.civil,
      CivilObservation(port.tick, port.nodeId.get, neighborhood)) match {
      case CivilDecision.Participate(destination, duration) =>
        if (port.depart(destination, duration)) {
          transition(ParticipationPhase.Outbound, CivilStatus.Active)
          port.updateCivil(port.civil.copy(mobilityWakeTick = Some(after(1))))
          Some(after(1))
        } else {
          port.report(Map("tick" -> port.tick, "destination_node_id" -> destination), "civil_route_unavailable")
          None
        }
      case CivilDecision.Withdraw if port.civil.phase == ParticipationPhase.Present => Some(startReturn())
      case CivilDecision.Withdraw | CivilDecision.RemainActive | CivilDecision.ContinueRoutine => None
    }
  }

  private def nextWake(mobility: Long): Long = {
    val c = port.civil
    val next = c.nextEvaluationTick.orElse {
      Option.when(port.tick < c.config.evaluationStartTick)(c.config.evaluationStartTick)
    }
    next.filter(t => t > port.tick && t < c.config.evaluationEndTick).fold(mobility)(math.min(_, mobility))
  }

  /** Called only when the mobility actor has actually entered an activity. */
  def activityWaiting(departureTick: Long): Long = {
    if (!port.civil.config.enabled || !port.canChangeActivity) return departureTick
    port.updateCivil(port.civil.copy(mobilityWakeTick = Some(departureTick)))
    port.publishPresence(stationary = true)
    if (port.civil.phase == ParticipationPhase.Outbound && port.atParticipation) {
      transition(ParticipationPhase.Present, CivilStatus.Active)
      port.updateCivil(port.civil.copy(presentUntilTick = Some(departureTick)))
    } else if (port.civil.phase == ParticipationPhase.Returning && port.atReturn) {
      port.restoreRoutine()
      transition(ParticipationPhase.Completed, if (isEpstein) port.civil.status else CivilStatus.Inactive)
      port.updateCivil(port.civil.copy(presentUntilTick = None, mobilityWakeTick = Some(after(1)), routineResumePending = true))
      return after(1)
    }
    evaluate().getOrElse(nextWake(departureTick))
  }

  /** Some means this is a social-only wake; the caller must finish exactly once. */
  def beforeMobilityWake(): Option[Long] = {
    port.civil.detention match {
      case Some(held) if port.tick < held.releaseTick => return Some(held.releaseTick)
      case Some(_) => releaseCustody()
      case None => ()
    }
    if (!port.civil.config.enabled || !port.canChangeActivity) return None
    if (port.civil.routineResumePending) {
      port.updateCivil(port.civil.copy(routineResumePending = false, mobilityWakeTick = None))
      return None
    }
    val c = port.civil
    if (c.phase == ParticipationPhase.Present && c.presentUntilTick.exists(_ <= port.tick))
      return Some(startReturn())
    evaluate() match {
      case Some(next) => return Some(next)
      case None => ()
    }
    if (port.civil.pendingPerception.nonEmpty) return None
    if (port.civil.routineFinished &&
        (port.civil.phase == ParticipationPhase.Routine || port.civil.phase == ParticipationPhase.Completed))
      return planFinished()
    port.civil.mobilityWakeTick match {
      case Some(wake) if port.tick < wake => Some(nextWake(wake))
      case _ =>
        if (port.civil.pendingPerception.isEmpty)
          port.updateCivil(port.civil.copy(mobilityWakeTick = None))
        None
    }
  }

  def observationReceived(observation: CivilNeighborhoodObservation): Long =
    evaluate(Some(observation)).getOrElse(beforeMobilityWake().getOrElse(after(1)))

  def planFinished(): Option[Long] = {
    val c = port.civil
    if (!c.config.enabled || !c.config.keepAliveAfterPlan || port.nodeId.isEmpty ||
        port.tick >= c.config.evaluationEndTick) None
    else {
      port.updateCivil(c.copy(routineFinished = true))
      val next = after(math.min(c.config.evaluationIntervalTicks, c.config.evaluationEndTick - port.tick))
      port.updateCivil(port.civil.copy(mobilityWakeTick = Some(next)))
      Some(nextWake(next))
    }
  }
}
