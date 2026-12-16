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
  private def isLemos: Boolean = port.civil.config.behavior == CivilBehaviorKind.Lemos2015
  private def reactive: Boolean = isEpstein || isLemos
  private def stationary: Boolean = Set(ParticipationPhase.Routine, ParticipationPhase.Present,
    ParticipationPhase.Completed).contains(port.civil.phase)
  private def siteMotion: Option[CivilSiteMotionConfig] = port.civil.config.spatialWalking.flatMap(_.siteMotion)
  private def hasSiteTarget: Boolean = siteMotion.exists(c => c.loop || port.civil.siteMotionIndex < c.waypoints.size)

  private def moveAtSite(): Unit = {
    val c = port.civil
    if (c.phase != ParticipationPhase.Present || !port.canChangeActivity || !hasSiteTarget ||
        !c.nextSiteMoveTick.exists(_ <= port.tick) || !c.presentUntilTick.exists(_ > port.tick)) return
    val motion = siteMotion.get
    val target = motion.waypoints((c.siteMotionIndex % motion.waypoints.size).toInt)
    val sequence = Math.addExact(c.siteMotionSequence, 1L)
    if (port.moveAtSite(target, sequence)) {
      port.updateCivil(port.civil.copy(siteMotionSequence = sequence, nextSiteMoveTick = None))
    } else {
      port.updateCivil(port.civil.copy(nextSiteMoveTick = Some(after(motion.intervalTicks))))
      port.report(Map("tick" -> port.tick, "target_x_m" -> target.x, "target_y_m" -> target.y), "civil_site_move_unavailable")
    }
  }

  def siteMotionReceived(reached: Boolean): Long = {
    val c = port.civil
    port.updateCivil(c.copy(pendingSiteMotion = None,
      siteMotionIndex = if (reached) Math.addExact(c.siteMotionIndex, 1L) else c.siteMotionIndex))
    port.updateCivil(port.civil.copy(nextSiteMoveTick =
      Option.when(hasSiteTarget)(after(siteMotion.get.intervalTicks))))
    if (port.civil.phase == ParticipationPhase.Present && port.civil.presentUntilTick.exists(_ <= port.tick)) startReturn()
    else if (port.civil.nextEvaluationTick.exists(_ <= port.tick) &&
        port.tick >= c.config.evaluationStartTick && port.tick < c.config.evaluationEndTick) after(1)
    else math.max(after(1), nextWake(port.civil.mobilityWakeTick.getOrElse(after(1))))
  }

  def detain(command: DetainCivilian): CivilArrestOutcome = {
    val c = port.civil
    def rejected(reason: CivilArrestReason) = CivilArrestOutcome(Some(command.arrestId), reason = reason)
    if (c.lastReleasedArrestId.contains(command.arrestId)) return rejected(CivilArrestReason.StaleRequest)
    c.detention match {
      case Some(held) if held.arrestId == command.arrestId =>
        return CivilArrestOutcome(Some(command.arrestId), accepted = true, reason = CivilArrestReason.Accepted,
          releaseTick = Some(held.releaseTick), confrontationUntilTick = held.confrontationUntilTick)
      case Some(_) => return rejected(CivilArrestReason.AlreadyDetained)
      case None => ()
    }
    if (!c.config.enabled || !c.config.detention.enabled) return rejected(CivilArrestReason.Disabled)
    if (command.durationTicks < (if (isLemos) 0 else 1) || command.durationTicks > c.config.detention.maximumDurationTicks ||
        command.confrontationTicks < 0 || (!isLemos && command.confrontationTicks > 0) || command.arrestId.isEmpty)
      return rejected(CivilArrestReason.DurationOutOfRange)
    if (port.nodeId != Some(command.nodeId)) return rejected(CivilArrestReason.WrongLocation)
    if (!port.canDetain || !stationary || c.status != CivilStatus.Active || c.routineResumePending)
      return rejected(CivilArrestReason.NotStationaryActive)
    val fightEnd = scala.util.Try(after(command.confrontationTicks)).toOption
    val release = fightEnd.flatMap(t => scala.util.Try(Math.addExact(t, command.durationTicks)).toOption)
    if (release.isEmpty) return rejected(CivilArrestReason.DurationOutOfRange)
    port.cancelCivilPerception()
    port.updateCivil(port.civil.copy(status = if (command.confrontationTicks > 0) CivilStatus.Fighting else CivilStatus.Detained, pendingPerception = None,
      detention = Some(CivilDetention(command.arrestId, command.nodeId, port.tick, release.get,
        c.mobilityWakeTick, c.presentUntilTick, Option.when(command.confrontationTicks > 0)(fightEnd.get)))))
    port.publishPresence(stationary = true)
    port.report(Map("tick" -> port.tick, "arrest_id" -> command.arrestId, "node_id" -> command.nodeId,
      "release_tick" -> release.get, "confrontation_until_tick" -> fightEnd.get),
      if (command.confrontationTicks > 0) "civil_confrontation_started" else "civil_detained")
    if (release.get == port.tick) {
      releaseCustody()
      port.scheduleCivilWake(after(1))
    } else port.scheduleCivilWake(if (command.confrontationTicks > 0) fightEnd.get else release.get)
    CivilArrestOutcome(Some(command.arrestId), accepted = true, reason = CivilArrestReason.Accepted, releaseTick = release,
      confrontationUntilTick = Option.when(command.confrontationTicks > 0)(fightEnd.get))
  }

  private def releaseCustody(): Unit = {
    val c = port.civil
    val held = c.detention.get
    val shift = if (c.config.detention.activityClock == CivilDetentionClock.PauseActivity) port.tick - held.beganTick else 0L
    val wake = held.activityWakeTick.map(t => Math.addExact(t, shift)).map(math.max(_, after(1)))
    val proposedEnd = if (c.config.detention.releasePolicy == CivilReleasePolicy.ReturnToRoutine && c.phase == ParticipationPhase.Present)
      Some(port.tick) else held.participationEndTick.map(t => Math.addExact(t, shift))
    val end = proposedEnd.map(t => c.config.eventEndTick.fold(t)(math.min(_, t)))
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
      transition(ParticipationPhase.Returning, if (reactive) port.civil.status else CivilStatus.Inactive)
      port.updateCivil(port.civil.copy(mobilityWakeTick = Some(after(1)), nextSiteMoveTick = None))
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

    val external = config.adhesion.exists(_.kind != CivilAdhesionKind.Model)
    val routine = c.phase == ParticipationPhase.Routine
    val planned = config.plannedParticipation && routine
    val modelDecision = reactive && !planned && !(external && routine)
    if (modelDecision && neighborhood.isEmpty) {
      port.requestObservation()
      return None
    }
    val remaining = config.evaluationEndTick - port.tick
    val nextEvaluation = after(math.min(config.evaluationIntervalTicks, remaining))
    val scheduled = planned || (routine && config.adhesion.exists(_.kind == CivilAdhesionKind.Scheduled))
    val next = Some(if (scheduled && port.tick < config.participationTick)
      math.min(nextEvaluation, config.participationTick) else nextEvaluation)
    port.updateCivil(c.copy(nextEvaluationTick = next, lastNeighborhood = neighborhood.orElse(c.lastNeighborhood)))
    port.report(Map("tick" -> port.tick, "node_id" -> port.nodeId.get,
      "behavior" -> config.behavior.toString), "civil_evaluation")
    if (isEpstein && modelDecision) {
      val assessed = EpsteinBehavior.assess(config.epstein, c.epsteinTraits.get, neighborhood.get)
      port.updateCivil(port.civil.copy(lastEpsteinEvaluation = Some(assessed)))
      socialStatus(if (assessed.active) CivilStatus.Active else CivilStatus.Inactive)
      port.report(Map("tick" -> port.tick, "grievance" -> assessed.grievance,
        "arrest_probability" -> assessed.arrestProbability, "net_risk" -> assessed.netRisk,
        "active" -> assessed.active, "other_active_citizens" -> neighborhood.get.otherActiveCitizens,
        "police" -> neighborhood.get.police, "legitimacy" -> neighborhood.get.legitimacy,
        "observation_tick" -> neighborhood.get.tick), "civil_epstein_decision")
    }
    if (isLemos && modelDecision) {
      val assessed = org.interscity.htc.model.civil.behavior.lemos.LemosBehavior.assess(
        config.lemos, c.lemosTraits.get, neighborhood.get, c.status)
      port.updateCivil(port.civil.copy(lastLemosEvaluation = Some(assessed)))
      socialStatus(if (assessed.active) CivilStatus.Active else CivilStatus.Inactive)
      port.report(Map("tick" -> port.tick, "legitimacy" -> assessed.legitimacy, "mode" -> config.lemos.mode.toString,
        "function" -> config.lemos.function.toString, "q" -> assessed.counts.quiet, "a" -> assessed.counts.active,
        "f" -> assessed.counts.fighting, "j" -> assessed.counts.jailed, "population" -> assessed.counts.total,
        "grievance" -> assessed.grievance, "arrest_probability" -> assessed.arrestProbability,
        "net_risk" -> assessed.netRisk, "active" -> assessed.active, "police" -> neighborhood.get.police), "civil_lemos_decision")
    }
    val eventClosed = config.eventEndTick.exists(_ <= port.tick)
    val decision = if (eventClosed && routine) CivilDecision.ContinueRoutine
    else if (external && routine) {
      val a = config.adhesion.get
      val accepted = c.adhesionAcceptedTick.nonEmpty || (a.kind match {
        case CivilAdhesionKind.Scheduled => port.tick >= config.participationTick
        case CivilAdhesionKind.Probability =>
          CivilRandom.unit(c.adhesionSeed.getOrElse(throw new IllegalStateException("adhesion seed not initialized")) ^
            CivilRandom.mixed(port.tick)) < a.probabilityPerEvaluation.get
        case CivilAdhesionKind.Never => false
        case CivilAdhesionKind.Model => false
      })
      if (accepted) {
        if (c.adhesionAcceptedTick.isEmpty) {
          port.updateCivil(port.civil.copy(adhesionAcceptedTick = Some(port.tick)))
          port.report(Map("tick" -> port.tick, "policy" -> a.kind.toString), "civil_adhesion_accepted")
        }
        CivilDecision.Participate(config.destinationNodeId.get, config.participationDurationTicks)
      } else CivilDecision.ContinueRoutine
    } else if (planned) {
      if (port.tick >= config.participationTick) CivilDecision.Participate(config.destinationNodeId.get,
        config.participationDurationTicks) else CivilDecision.ContinueRoutine
    } else CivilBehavior.forKind(config.behavior).evaluate(port.civil,
      CivilObservation(port.tick, port.nodeId.get, neighborhood))
    decision match {
      case CivilDecision.Participate(destination, duration) =>
        if (eventClosed || (config.adhesion.nonEmpty && c.phase == ParticipationPhase.Completed)) None
        else if (port.depart(destination, duration)) {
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
    val social = next.filter(t => t > port.tick && t < c.config.evaluationEndTick).fold(mobility)(math.min(_, mobility))
    c.nextSiteMoveTick.filter(t => c.phase == ParticipationPhase.Present && t > port.tick).fold(social)(math.min(_, social))
  }

  /** Called only when the mobility actor has actually entered an activity. */
  def activityWaiting(departureTick: Long): Long = {
    if (!port.civil.config.enabled || !port.canChangeActivity) return departureTick
    if (port.civil.phase == ParticipationPhase.Outbound && port.atParticipation &&
        port.civil.config.eventEndTick.exists(_ <= port.tick)) {
      port.report(Map("tick" -> port.tick), "civil_arrived_after_event")
      return startReturn()
    }
    val activityEnd = if (port.civil.phase == ParticipationPhase.Outbound && port.atParticipation)
      port.civil.config.eventEndTick.fold(departureTick)(math.min(_, departureTick)) else departureTick
    port.updateCivil(port.civil.copy(mobilityWakeTick = Some(activityEnd)))
    port.publishPresence(stationary = true)
    if (port.civil.phase == ParticipationPhase.Outbound && port.atParticipation) {
      transition(ParticipationPhase.Present, CivilStatus.Active)
      port.updateCivil(port.civil.copy(presentUntilTick = Some(activityEnd), siteMotionIndex = 0,
        nextSiteMoveTick = siteMotion.map(m => after(m.intervalTicks))))
    } else if (port.civil.phase == ParticipationPhase.Returning && port.atReturn) {
      port.restoreRoutine()
      transition(ParticipationPhase.Completed, if (reactive) port.civil.status else CivilStatus.Inactive)
      port.updateCivil(port.civil.copy(presentUntilTick = None, mobilityWakeTick = Some(after(1)), routineResumePending = true))
      return after(1)
    }
    evaluate().getOrElse(nextWake(activityEnd))
  }

  /** Some means this is a social-only wake; the caller must finish exactly once. */
  def beforeMobilityWake(): Option[Long] = {
    port.civil.detention.filter(h => port.civil.status == CivilStatus.Fighting && h.confrontationUntilTick.exists(_ <= port.tick)).foreach { held =>
      port.updateCivil(port.civil.copy(status = CivilStatus.Detained))
      port.publishPresence(stationary = true)
      port.report(Map("tick" -> port.tick, "arrest_id" -> held.arrestId, "node_id" -> held.nodeId,
        "release_tick" -> held.releaseTick), "civil_detained")
    }
    port.civil.detention match {
      case Some(held) if held.confrontationUntilTick.exists(_ > port.tick) => return held.confrontationUntilTick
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
    if ((c.phase == ParticipationPhase.Present || (c.phase == ParticipationPhase.Outbound && port.atParticipation)) &&
        c.presentUntilTick.exists(_ <= port.tick))
      return Some(startReturn())
    evaluate() match {
      case Some(next) => return Some(next)
      case None => ()
    }
    if (port.civil.pendingPerception.nonEmpty) return None
    moveAtSite()
    if (port.civil.pendingSiteMotion.nonEmpty) return None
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

  def observationReceived(observation: CivilNeighborhoodObservation): Option[Long] =
    evaluate(Some(observation)).orElse(beforeMobilityWake())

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
