package org.interscity.htc.model.civil.behavior.lemos

import org.interscity.htc.model.civil.behavior.*
import org.interscity.htc.model.civil.behavior.epstein.*
import org.interscity.htc.model.civil.entity.state.*

enum LemosLegitimacyMode { case None, Global, Agents }
enum LemosLegitimacyFunction { case WeightedAverage, GeometricMean, SystemSupport, Justification }

final case class LemosCounts(quiet: Long = 0, active: Long = 0, fighting: Long = 0, jailed: Long = 0) {
  require(Vector(quiet, active, fighting, jailed).forall(_ >= 0), "negative Lemos population")
  @com.fasterxml.jackson.annotation.JsonIgnore
  val total: Long = Vector(quiet, active, fighting, jailed).foldLeft(0L)(Math.addExact)
  def add(status: CivilStatus): LemosCounts = status match {
    case CivilStatus.Inactive => copy(quiet = Math.addExact(quiet, 1))
    case CivilStatus.Active => copy(active = Math.addExact(active, 1))
    case CivilStatus.Fighting => copy(fighting = Math.addExact(fighting, 1))
    case CivilStatus.Detained => copy(jailed = Math.addExact(jailed, 1))
  }
}
final case class LemosObservation(localOthers: LemosCounts, global: LemosCounts,
  lastNonemptyGlobal: Option[LemosCounts] = None)
final case class LemosPopulationSnapshot(tick: Long, counts: LemosCounts, lastNonempty: Option[LemosCounts])
final case class LemosConfig(initialLegitimacy: Double = 0.85, mode: LemosLegitimacyMode = LemosLegitimacyMode.Global,
  function: LemosLegitimacyFunction = LemosLegitimacyFunction.WeightedAverage,
  individual: EpsteinConfig = EpsteinConfig()) {
  require(EpsteinConfig.unitInterval(initialLegitimacy), "invalid Lemos initial legitimacy")
}
final case class LemosEvaluation(legitimacy: Double, counts: LemosCounts, grievance: Double,
  arrestProbability: Double, netRisk: Double, active: Boolean, observationTick: Long)

object LemosLegitimacy {
  def compute(initial: Double, counts: LemosCounts, function: LemosLegitimacyFunction): Double = {
    require(EpsteinConfig.unitInterval(initial), "invalid initial legitimacy")
    if (counts.total == 0) return initial
    val n = counts.total.toDouble
    val consent = counts.quiet.toDouble / n
    val quotient = (BigInt(counts.total) / (BigInt(counts.active) + counts.fighting + counts.jailed + 1)).toDouble
    val support = -math.expm1(-(math.log(2) / 2) * quotient)
    val justification = 0.5 * (1 - (counts.active.toDouble + counts.fighting.toDouble) / n) + 0.5 * support
    initial * (function match {
      case LemosLegitimacyFunction.WeightedAverage => 0.5 * consent + 0.5 * justification
      case LemosLegitimacyFunction.GeometricMean => math.cbrt(consent * justification * consent)
      case LemosLegitimacyFunction.SystemSupport => support
      case LemosLegitimacyFunction.Justification => justification
    })
  }
}

object LemosBehavior extends CivilBehavior {
  def assess(config: LemosConfig, traits: EpsteinTraits, observation: CivilNeighborhoodObservation,
    ownStatus: CivilStatus): LemosEvaluation = {
    val population = observation.lemos.getOrElse(throw new IllegalArgumentException("Lemos observation is missing"))
    val counts = config.mode match {
      case LemosLegitimacyMode.Agents => population.localOthers.add(ownStatus)
      case _ => if (population.global.total > 0) population.global
        else population.lastNonemptyGlobal.getOrElse(LemosCounts())
    }
    val legitimacy = if (config.mode == LemosLegitimacyMode.None) config.initialLegitimacy
      else LemosLegitimacy.compute(config.initialLegitimacy, counts, config.function)
    val result = EpsteinBehavior.assess(config.individual.copy(riskFormula = EpsteinRiskFormula.NetLogoFloor), traits,
      observation.copy(legitimacy = legitimacy, otherActiveCitizens = Math.toIntExact(population.localOthers.active)))
    LemosEvaluation(legitimacy, counts, result.grievance, result.arrestProbability, result.netRisk, result.active, observation.tick)
  }
  def evaluate(state: CivilState, observation: CivilObservation): CivilDecision = {
    val active = state.lastLemosEvaluation.filter(_.observationTick == observation.tick)
      .getOrElse(assess(state.config.lemos, state.lemosTraits.get, observation.neighborhood.get, state.status)).active
    if (!active) CivilDecision.Withdraw
    else state.phase match {
      case ParticipationPhase.Routine | ParticipationPhase.Completed =>
        CivilDecision.Participate(state.config.destinationNodeId.get, state.config.participationDurationTicks)
      case _ => CivilDecision.RemainActive
    }
  }
}
