package org.interscity.htc.model.civil.behavior

import org.interscity.htc.model.civil.entity.state.*

final case class CivilObservation(tick: Long, nodeId: Long, neighborhood: Option[CivilNeighborhoodObservation] = None)

enum CivilDecision:
  case ContinueRoutine
  case Participate(destinationNodeId: Long, durationTicks: Long)
  case RemainActive, Withdraw

trait CivilBehavior {
  def evaluate(state: CivilState, observation: CivilObservation): CivilDecision
}

/** A deterministic fixture for the coupling, not an implementation of Epstein. */
object ScheduledCivilBehavior extends CivilBehavior {
  def evaluate(state: CivilState, observation: CivilObservation): CivilDecision =
    if (state.phase == ParticipationPhase.Routine && observation.tick >= state.config.participationTick)
      CivilDecision.Participate(state.config.destinationNodeId.get, state.config.participationDurationTicks)
    else CivilDecision.ContinueRoutine
}

object CivilBehavior {
  def forKind(kind: CivilBehaviorKind): CivilBehavior = kind match {
    case CivilBehaviorKind.Scheduled => ScheduledCivilBehavior
    case CivilBehaviorKind.Lemos2015 => org.interscity.htc.model.civil.behavior.lemos.LemosBehavior
    case CivilBehaviorKind.Epstein => org.interscity.htc.model.civil.behavior.epstein.EpsteinBehavior
  }
}
