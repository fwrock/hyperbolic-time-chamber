package org.interscity.htc.model.civil.behavior.epstein

import org.interscity.htc.model.civil.behavior.*
import org.interscity.htc.model.civil.entity.state.*

enum EpsteinRiskFormula:
  case Continuous, NetLogoFloor

final case class EpsteinConfig(
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Double])
  hardship: Option[Double] = None,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Double])
  riskAversion: Option[Double] = None,
  threshold: Double = 0.1,
  arrestScale: Double = math.log(10.0),
  riskFormula: EpsteinRiskFormula = EpsteinRiskFormula.Continuous,
  seed: Long = 0L
) {
  require(hardship.forall(EpsteinConfig.unitInterval), "Epstein hardship must be in [0,1]")
  require(riskAversion.forall(EpsteinConfig.unitInterval), "Epstein riskAversion must be in [0,1]")
  require(threshold.isFinite && threshold >= 0, "Epstein threshold must be finite and nonnegative")
  require(arrestScale.isFinite && arrestScale > 0, "Epstein arrestScale must be finite and positive")
}

object EpsteinConfig {
  def unitInterval(value: Double): Boolean = value.isFinite && value >= 0 && value <= 1

  private def uniform(seed: Long): Double = {
    var value = seed + 0x9e3779b97f4a7c15L
    value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L
    value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL
    ((value ^ (value >>> 31)) >>> 11).toDouble / 9007199254740992.0
  }

  def traits(config: EpsteinConfig, personId: Long): EpsteinTraits =
    EpsteinTraits(config.hardship.getOrElse(uniform(config.seed ^ personId)),
      config.riskAversion.getOrElse(uniform(config.seed ^ personId ^ 0x632be59bd9b4e019L)))
}

final case class EpsteinTraits(hardship: Double, riskAversion: Double) {
  require(EpsteinConfig.unitInterval(hardship) && EpsteinConfig.unitInterval(riskAversion), "invalid Epstein traits")
}

final case class EpsteinEvaluation(grievance: Double, arrestProbability: Double, netRisk: Double, active: Boolean)

object EpsteinBehavior extends CivilBehavior {
  def assess(config: EpsteinConfig, traits: EpsteinTraits, observation: CivilNeighborhoodObservation): EpsteinEvaluation = {
    val ratio = observation.police.toDouble / (observation.otherActiveCitizens.toDouble + 1.0)
    val effectiveRatio = config.riskFormula match {
      case EpsteinRiskFormula.Continuous => ratio
      case EpsteinRiskFormula.NetLogoFloor => math.floor(ratio)
    }
    val probability = -math.expm1(-config.arrestScale * effectiveRatio)
    val grievance = traits.hardship * (1.0 - observation.legitimacy)
    val risk = traits.riskAversion * probability
    EpsteinEvaluation(grievance, probability, risk, grievance - risk > config.threshold)
  }

  def evaluate(state: CivilState, observation: CivilObservation): CivilDecision = {
    val result = assess(state.config.epstein, state.epsteinTraits.get, observation.neighborhood.get)
    if (!result.active) CivilDecision.Withdraw
    else state.phase match {
      case ParticipationPhase.Routine | ParticipationPhase.Completed =>
        CivilDecision.Participate(state.config.destinationNodeId.get, state.config.participationDurationTicks)
      case _ => CivilDecision.RemainActive
    }
  }
}
