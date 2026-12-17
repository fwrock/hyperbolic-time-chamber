package org.interscity.htc.model.civil.entity.state

import com.typesafe.config.Config
import org.interscity.htc.model.civil.behavior.epstein.*

enum CivilBehaviorKind:
  case Scheduled, Epstein, Lemos2015

enum CivilStatus:
  case Inactive, Active, Detained, Fighting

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
  detention: CivilDetentionConfig = CivilDetentionConfig(),
  plannedParticipation: Boolean = false,
  spatialWalking: Option[CivilSpatialConfig] = None,
  lemos: org.interscity.htc.model.civil.behavior.lemos.LemosConfig = org.interscity.htc.model.civil.behavior.lemos.LemosConfig(),
  harCapture: Option[HarCivilCaptureConfig] = None,
  harPerception: Option[HarCivilPerceptionConfig] = None,
  harRuntime: Option[HarRuntimeConfig] = None,
  adhesion: Option[CivilAdhesionConfig] = None,
  eventEndTick: Option[Long] = None,
  eventId: Option[String] = None
) {
  require(eventId.forall(_.trim.nonEmpty), "civil eventId must be nonempty")
  require(!plannedParticipation || adhesion.isEmpty, "use adhesion or legacy plannedParticipation, not both")
  require(!adhesion.exists(_.kind == CivilAdhesionKind.Model) || behavior != CivilBehaviorKind.Scheduled,
    "Model adhesion requires an endogenous behavior")
  require(eventEndTick.forall(t => t > evaluationStartTick), "eventEndTick must follow evaluationStartTick")
  require(!enabled || !adhesion.exists(_.kind == CivilAdhesionKind.Scheduled) || participationTick < evaluationEndTick,
    "scheduled adhesion must precede evaluationEndTick")
  require(harCapture.isEmpty || !enabled || (harRuntime.nonEmpty && behavior == CivilBehaviorKind.Scheduled), "HAR capture cannot run alongside legacy civil behavior")
  require(harRuntime.isEmpty || !enabled || behavior == CivilBehaviorKind.Scheduled,
    "HAR runtime cannot run alongside Epstein/Lemos decisions")
  require(harRuntime.isEmpty || spatialWalking.forall(_.siteMotion.isEmpty),
    "HAR runtime cannot run alongside independent site motion")
  require(!harRuntime.exists(_.captureTeamPerception) || harCapture.forall(_.trackModeChanges),
    "HAR capture team perception requires capture tracking across mode changes")
  require(evaluationIntervalTicks > 0, "civil evaluationIntervalTicks must be positive")
  require(evaluationStartTick >= 0 && evaluationEndTick > evaluationStartTick, "invalid civil evaluation window")
  require(participationTick >= 0, "civil participationTick must be nonnegative")
  require(participationDurationTicks > 0, "civil participationDurationTicks must be positive")
  require(!enabled || destinationNodeId.nonEmpty, "enabled civil behavior requires destinationNodeId")
  require(!enabled || adhesion.nonEmpty || (!plannedParticipation && behavior != CivilBehaviorKind.Scheduled) || participationTick < evaluationEndTick,
    "civil participationTick must precede evaluationEndTick")
  require(!enabled || behavior == CivilBehaviorKind.Scheduled || environment.nonEmpty,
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
      require(c.hasPath("adhesion.kind") || !c.hasPath("adhesion.probability-per-evaluation"),
        "adhesion probability requires an explicit kind")
      CivilConfig(
        enabled = c.getBoolean("enabled"),
        behavior = CivilBehaviorKind.valueOf(c.getString("behavior")),
        evaluationIntervalTicks = c.getLong("evaluation-interval-ticks"),
        evaluationStartTick = c.getLong("evaluation-start-tick"),
        evaluationEndTick = c.getLong("evaluation-end-tick"),
        participationTick = c.getLong("participation-tick"),
        plannedParticipation = c.getBoolean("planned-participation"),
        eventId = Option.when(c.hasPath("event-id"))(c.getString("event-id")),
        eventEndTick = Option.when(c.hasPath("event-end-tick"))(c.getLong("event-end-tick")),
        adhesion = Option.when(c.hasPath("adhesion.kind")) {
          val a = c.getConfig("adhesion")
          CivilAdhesionConfig(CivilAdhesionKind.valueOf(a.getString("kind")),
            Option.when(a.hasPath("probability-per-evaluation"))(a.getDouble("probability-per-evaluation")),
            if (a.hasPath("seed")) a.getLong("seed") else 0L)
        },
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
  lastReleasedArrestId: Option[String] = None,
  siteMotionIndex: Long = 0L,
  siteMotionSequence: Long = 0L,
  nextSiteMoveTick: Option[Long] = None,
  pendingSiteMotion: Option[CivilPendingSiteMotion] = None,
  lemosTraits: Option[EpsteinTraits] = None,
  lastLemosEvaluation: Option[org.interscity.htc.model.civil.behavior.lemos.LemosEvaluation] = None,
  harState: Option[org.interscity.htc.model.civil.behavior.har.HarState] = None,
  harCapture: HarCivilCaptureState = HarCivilCaptureState(),
  harSignalHistory: Vector[HarCivilSignalFrame] = Vector.empty,
  harRuntime: HarRuntimeState = HarRuntimeState(),
  harSignalPlanEnded: Option[Long] = None,
  harRetreat: HarRetreatState = HarRetreatState(),
  harAttack: HarAttackState = HarAttackState(),
  adhesionSeed: Option[Long] = None,
  adhesionAcceptedTick: Option[Long] = None
) {
  def initialized(personId: Long): CivilState = {
    val prepared = if (config.adhesion.nonEmpty && adhesionSeed.isEmpty)
      copy(adhesionSeed = Some(org.interscity.htc.model.civil.support.CivilRandom.mixed(config.adhesion.get.seed ^ personId)))
    else this
    prepared.initializeBehavior(personId)
  }

  private def initializeBehavior(personId: Long): CivilState =
    if (config.harRuntime.nonEmpty && harState.isEmpty) {
      val c = config.harRuntime.get
      copy(harState = Some(org.interscity.htc.model.civil.behavior.har.HarInitialization.initialize(c.individual, personId).copy(mode = c.initialMode)))
    } else if (config.enabled && config.behavior == CivilBehaviorKind.Epstein && epsteinTraits.isEmpty)
      copy(epsteinTraits = Some(EpsteinConfig.traits(config.epstein, personId)))
    else if (config.enabled && config.behavior == CivilBehaviorKind.Lemos2015 && lemosTraits.isEmpty)
      copy(lemosTraits = Some(EpsteinConfig.traits(config.lemos.individual, personId)))
    else this
}
