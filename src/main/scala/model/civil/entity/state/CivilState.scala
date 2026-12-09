package org.interscity.htc.model.civil.entity.state

import com.typesafe.config.Config
import org.interscity.htc.model.civil.behavior.epstein.*

enum CivilBehaviorKind:
  case Scheduled, Epstein

enum CivilStatus:
  case Inactive, Active, Detained

enum ParticipationPhase:
  case Routine, Outbound, Present, Returning, Completed

enum CivilResumePolicy:
  case InterruptedActivity, NextActivity

final case class CivilConfig(
  enabled: Boolean = false,
  behavior: CivilBehaviorKind = CivilBehaviorKind.Scheduled,
  evaluationIntervalTicks: Long = 60L,
  evaluationStartTick: Long = 0L,
  evaluationEndTick: Long = 86400L,
  participationTick: Long = 3600L,
  destinationNodeId: Option[Long] = None,
  participationDurationTicks: Long = 600L,
  resumePolicy: CivilResumePolicy = CivilResumePolicy.InterruptedActivity,
  keepAliveAfterPlan: Boolean = true,
  environment: Option[CivilEnvironmentRef] = None,
  epstein: EpsteinConfig = EpsteinConfig(),
  detention: CivilDetentionConfig = CivilDetentionConfig()
) {
  require(evaluationIntervalTicks > 0, "civil evaluationIntervalTicks must be positive")
  require(evaluationStartTick >= 0 && evaluationEndTick > evaluationStartTick, "invalid civil evaluation window")
  require(participationTick >= 0, "civil participationTick must be nonnegative")
  require(participationDurationTicks > 0, "civil participationDurationTicks must be positive")
  require(!enabled || destinationNodeId.nonEmpty, "enabled civil behavior requires destinationNodeId")
  require(!enabled || behavior != CivilBehaviorKind.Scheduled || participationTick < evaluationEndTick,
    "civil participationTick must precede evaluationEndTick")
  require(!enabled || behavior != CivilBehaviorKind.Epstein || environment.nonEmpty,
    "Epstein behavior requires a civil environment")

  def validatePlan(hasFixedPrivateVehicleLeg: Boolean): Unit =
    require(!enabled || resumePolicy != CivilResumePolicy.NextActivity || !hasFixedPrivateVehicleLeg,
      "civil NextActivity cannot resume a plan with fixed private-vehicle legs; use InterruptedActivity or dynamic mode decisions")
}

object CivilConfig {
  def fromConfig(root: Config): CivilConfig = {
    if (!root.hasPath("htc.civil")) CivilConfig()
    else {
      val c = root.withFallback(org.interscity.htc.core.util.scenario.ScenarioDefaults.config).getConfig("htc.civil")
      CivilConfig(
        enabled = c.getBoolean("enabled"),
        behavior = CivilBehaviorKind.valueOf(c.getString("behavior")),
        evaluationIntervalTicks = c.getLong("evaluation-interval-ticks"),
        evaluationStartTick = c.getLong("evaluation-start-tick"),
        evaluationEndTick = c.getLong("evaluation-end-tick"),
        participationTick = c.getLong("participation-tick"),
        destinationNodeId = Option.when(c.hasPath("destination-node-id"))(c.getLong("destination-node-id")),
        participationDurationTicks = c.getLong("participation-duration-ticks"),
        resumePolicy = CivilResumePolicy.valueOf(c.getString("resume-policy")),
        keepAliveAfterPlan = c.getBoolean("keep-alive-after-plan"),
        environment = Option.when(c.hasPath("environment-id"))(CivilEnvironmentRef(c.getLong("environment-id"),
          org.interscity.htc.core.enumeration.CreationTypeEnum.valueOf(c.getString("environment-creation-type")))),
        detention = CivilDetentionConfig(c.getBoolean("detention.enabled"), c.getLong("detention.maximum-duration-ticks"),
          CivilReleasePolicy.valueOf(c.getString("detention.release-policy")),
          CivilDetentionClock.valueOf(c.getString("detention.activity-clock"))),
        epstein = EpsteinConfig(
          hardship = Option.when(c.hasPath("epstein.hardship"))(c.getDouble("epstein.hardship")),
          riskAversion = Option.when(c.hasPath("epstein.risk-aversion"))(c.getDouble("epstein.risk-aversion")),
          threshold = c.getDouble("epstein.threshold"),
          arrestScale = c.getDouble("epstein.arrest-scale"),
          riskFormula = EpsteinRiskFormula.valueOf(c.getString("epstein.risk-formula")),
          seed = c.getLong("epstein.seed")
        )
      )
    }
  }
}

/** All scheduling and participation progress must survive snapshots and rollback. */
final case class CivilState(
  config: CivilConfig = CivilConfig(),
  status: CivilStatus = CivilStatus.Inactive,
  phase: ParticipationPhase = ParticipationPhase.Routine,
  nextEvaluationTick: Option[Long] = None,
  mobilityWakeTick: Option[Long] = None,
  presentUntilTick: Option[Long] = None,
  routineFinished: Boolean = false,
  epsteinTraits: Option[EpsteinTraits] = None,
  lastNeighborhood: Option[CivilNeighborhoodObservation] = None,
  lastEpsteinEvaluation: Option[EpsteinEvaluation] = None,
  perceptionRequestId: Long = 0L,
  pendingPerception: Option[CivilPendingPerception] = None,
  routineResumePending: Boolean = false,
  detention: Option[CivilDetention] = None,
  lastReleasedArrestId: Option[String] = None
) {
  def initialized(personId: Long): CivilState =
    if (config.enabled && config.behavior == CivilBehaviorKind.Epstein && epsteinTraits.isEmpty)
      copy(epsteinTraits = Some(EpsteinConfig.traits(config.epstein, personId)))
    else this
}
