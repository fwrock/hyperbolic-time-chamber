package org.interscity.htc.model.civil.behavior.har

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.model.civil.entity.state.CivilEntityRef
import org.interscity.htc.model.civil.support.CivilRandom

enum HarMode { case Peaceful, Violent, Retreat }
enum HarIntention { case Flock, Attack, Retreat, Hold }
enum HarEventKind { case SpatialIncursion, Outnumbered, FeelingArrested, BeingArrested, Surrounded }
enum HarEmotionKind { case Fear, FearConfirmed, Anger, Joy, Hope, Sadness }
enum HarActionKind { case None, Attack, Retreat }
enum HarStepRejection { case StaleTick, ConflictingReplay, SkippedCycle, BudgetExceeded, InvalidAction, UnknownCause, UnstableLikingStep }

final case class HarConfig(
  @JsonDeserialize(contentAs = classOf[java.lang.Double]) grievance: Option[Double] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Double]) riskAversion: Option[Double] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Double]) neuroticism: Option[Double] = None,
  violenceThreshold: Double = 1, initialEnergy: Double = 300,
  attackEnergyPerSecond: Double = 1, retreatEnergyPerSecond: Double = 1,
  likingRate: Double = 8.5e-4, initialLiking: Double = 0, stepSeconds: Double = 1,
  seed: Long = 0, maxPoliceContacts: Int = 256, maxSignals: Int = 256) {
  require(Vector(grievance, riskAversion, neuroticism).flatten.forall(HarConfig.unit), "invalid HAR individual parameter")
  require(HarConfig.unit(violenceThreshold), "invalid HAR violence threshold")
  require(Vector(initialEnergy, attackEnergyPerSecond, retreatEnergyPerSecond, likingRate).forall(v => v.isFinite && v >= 0), "invalid HAR energy or rate")
  require(initialLiking.isFinite && math.abs(initialLiking) <= 1, "invalid HAR initial liking")
  require(stepSeconds.isFinite && stepSeconds > 0 && maxPoliceContacts > 0 && maxSignals > 0, "invalid HAR step or budget")
}
object HarConfig { def unit(v: Double): Boolean = v.isFinite && v >= 0 && v <= 1 }
final case class HarTraits(grievance: Double, riskAversion: Double, neuroticism: Double) {
  require(Vector(grievance, riskAversion, neuroticism).forall(HarConfig.unit), "invalid HAR traits")
}
final case class HarPoliceEvent(id: String, kind: HarEventKind, officer: Option[CivilEntityRef] = None) {
  require(id.nonEmpty && id.length <= 128, "invalid HAR event identity")
}
final case class HarEmotionSignal(id: String, kind: HarEmotionKind, officer: Option[CivilEntityRef] = None) {
  require(id.nonEmpty && id.length <= 128, "invalid HAR emotion identity")
}
final case class HarPoliceLiking(officer: CivilEntityRef, value: Double) {
  require(value.isFinite && math.abs(value) <= 1, "invalid HAR police liking")
}
final case class HarCompletedAction(kind: HarActionKind = HarActionKind.None, seconds: Double = 0) {
  require(seconds.isFinite && seconds >= 0, "invalid HAR action interval")
}
/** Inputs describe one confirmed observation and the action completed since the previous step. */
final case class HarFrame(tick: Long, arrestProbability: Double, events: Vector[HarPoliceEvent] = Vector.empty,
  metPolice: Vector[CivilEntityRef] = Vector.empty, perceivedEmotions: Vector[HarEmotionSignal] = Vector.empty,
  arrestOtherAround: Boolean = false, surrounded: Boolean = false, triedRetreat: Boolean = false,
  completedAction: HarCompletedAction = HarCompletedAction()) {
  require(tick >= 0 && HarConfig.unit(arrestProbability), "invalid HAR frame time or probability")
  def canonical: HarFrame = copy(
    events = events.distinct.sortBy(e => (e.id, e.kind.toString, e.officer.map(_.key).getOrElse(""))),
    metPolice = metPolice.distinct.sortBy(_.key),
    perceivedEmotions = perceivedEmotions.distinct.sortBy(e => (e.id, e.kind.toString, e.officer.map(_.key).getOrElse(""))))
}
final case class HarBeliefs(triedRetreat: Boolean = false, arrestOtherAround: Boolean = false, surrounded: Boolean = false)
final case class HarEvaluation(netGrievance: Double, policeLiking: Double, threshold: Double, fearConfirmed: Boolean,
  intention: HarIntention)
final case class HarState(config: HarConfig, traits: HarTraits, mode: HarMode, energy: Double,
  policeLiking: Vector[HarPoliceLiking] = Vector.empty, beliefs: HarBeliefs = HarBeliefs(),
  emotions: Vector[HarEmotionSignal] = Vector.empty, lastFrame: Option[HarFrame] = None,
  evaluation: Option[HarEvaluation] = None) {
  require(energy.isFinite, "invalid HAR energy")
  require(policeLiking.map(_.officer.key).distinct.size == policeLiking.size, "duplicate HAR police contact")
}

object HarInitialization {
  def initialize(config: HarConfig, entityId: Long): HarState = {
    def sample(channel: Long): Double = CivilRandom.unit(config.seed ^ entityId ^ channel)
    val traits = HarTraits(config.grievance.getOrElse(sample(0x24f17bL)),
      config.riskAversion.getOrElse(sample(0x51e9a3L)), config.neuroticism.getOrElse(sample(0x7adf31L)))
    HarState(config, traits, HarMode.Peaceful, config.initialEnergy)
  }
}
