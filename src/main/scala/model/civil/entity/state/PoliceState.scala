package org.interscity.htc.model.civil.entity.state

import com.typesafe.config.Config
import org.interscity.htc.core.enumeration.CreationTypeEnum

enum PoliceTargetSelection:
  case Uniform, LowestId

enum PoliceVision:
  case Neighborhood, CoLocated

enum CivilReleasePolicy:
  case ReturnToRoutine, ReevaluateAtLocation

enum CivilDetentionClock:
  case KeepDeadline, PauseActivity

final case class CivilDetentionConfig(enabled: Boolean = true, maximumDurationTicks: Long = 86400L,
  releasePolicy: CivilReleasePolicy = CivilReleasePolicy.ReturnToRoutine,
  activityClock: CivilDetentionClock = CivilDetentionClock.KeepDeadline) {
  require(maximumDurationTicks > 0, "maximum civil detention duration must be positive")
}

final case class CivilDetention(arrestId: String, nodeId: Long, beganTick: Long, releaseTick: Long,
  activityWakeTick: Option[Long], participationEndTick: Option[Long], confrontationUntilTick: Option[Long] = None)

final case class LemosPolicingConfig(confrontationCycles: Long = 0, cycleTicks: Long = 1) {
  require(confrontationCycles >= 0 && cycleTicks > 0, "invalid Lemos confrontation timing")
  @com.fasterxml.jackson.annotation.JsonIgnore
  val confrontationTicks: Long = Math.multiplyExact(confrontationCycles, cycleTicks)
}

final case class CivilEntityRef(id: Long, classType: String, actorType: CreationTypeEnum = CreationTypeEnum.LoadBalancedDistributed) {
  def key: String = s"${classType.stripPrefix("org.interscity.htc.model.")}:$id"
}

final case class PoliceConfig(
  enabled: Boolean = false,
  environment: Option[CivilEnvironmentRef] = None,
  actionIntervalTicks: Long = 60L,
  actionStartTick: Long = 0L,
  actionEndTick: Long = 86400L,
  vision: PoliceVision = PoliceVision.Neighborhood,
  requireSameNode: Boolean = true,
  targetSelection: PoliceTargetSelection = PoliceTargetSelection.Uniform,
  arrestProbability: Double = 1.0,
  minimumJailTicks: Long = 1L,
  maximumJailTicks: Long = 300L,
  seed: Long = 0L,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Long])
  patrolNodes: List[Long] = Nil,
  patrolDwellTicks: Long = 60L,
  patrolRetryTicks: Long = 60L,
  keepAliveAfterPlan: Boolean = true,
  lemos: Option[LemosPolicingConfig] = None,
  har: Option[HarPoliceConfig] = None,
  harImpact: Option[HarImpactConfig] = None
) {
  require(har.isEmpty || !enabled, "HAR team control cannot run alongside autonomous legacy policing")
  require(!enabled || environment.nonEmpty, "enabled police requires a civil environment")
  require(actionIntervalTicks > 0 && actionStartTick >= 0 && actionEndTick > actionStartTick, "invalid police action timing")
  require(arrestProbability.isFinite && arrestProbability >= 0 && arrestProbability <= 1, "invalid arrest probability")
  require(minimumJailTicks >= (if (lemos.nonEmpty) 0 else 1) && maximumJailTicks >= minimumJailTicks, "invalid police jail duration range")
  require(patrolDwellTicks > 0 && patrolRetryTicks > 0, "invalid police patrol timing")
}

object PoliceConfig {
  def fromConfig(root: Config): PoliceConfig = {
    import scala.jdk.CollectionConverters.*
    val c = root.withFallback(org.interscity.htc.core.util.scenario.ScenarioDefaults.config).getConfig("htc.civil.police")
    val environment = if (c.hasPath("environment-id")) Some(CivilEnvironmentRef(c.getLong("environment-id"),
      CreationTypeEnum.valueOf(c.getString("environment-creation-type"))))
      else if (root.hasPath("htc.civil.environment-id")) Some(CivilEnvironmentRef(root.getLong("htc.civil.environment-id"),
        CreationTypeEnum.valueOf(root.getString("htc.civil.environment-creation-type")))) else None
    PoliceConfig(c.getBoolean("enabled"), environment, c.getLong("action-interval-ticks"),
      c.getLong("action-start-tick"), c.getLong("action-end-tick"), PoliceVision.valueOf(c.getString("vision")),
      c.getBoolean("require-same-node"), PoliceTargetSelection.valueOf(c.getString("target-selection")),
      c.getDouble("arrest-probability"), c.getLong("minimum-jail-ticks"), c.getLong("maximum-jail-ticks"),
      c.getLong("seed"), c.getLongList("patrol-nodes").asScala.map(_.longValue).toList,
      c.getLong("patrol-dwell-ticks"), c.getLong("patrol-retry-ticks"), c.getBoolean("keep-alive-after-plan"))
  }
}

final case class PolicePendingAction(requestId: Long, nodeId: Long, tick: Long)
final case class PoliceState(config: PoliceConfig = PoliceConfig(), nextActionTick: Option[Long] = None,
  mobilityWakeTick: Option[Long] = None, requestId: Long = 0L, pendingAction: Option[PolicePendingAction] = None,
  routineFinished: Boolean = false, patrolIndex: Int = 0, lastOutcome: Option[CivilArrestOutcome] = None,
  busyUntilTick: Option[Long] = None, harMotion: HarPoliceMotionState = HarPoliceMotionState(),
  harPerception: HarPolicePerceptionState = HarPolicePerceptionState(),
  harMissions: HarPoliceMissionState = HarPoliceMissionState(), harImpact: HarImpactState = HarImpactState())

enum CivilArrestReason:
  case Accepted, Disabled, NoTarget, NotStationaryActive, WrongLocation, AlreadyDetained, DurationOutOfRange, StaleRequest
  case PoliceBusy

final case class CivilArrestOutcome(arrestId: Option[String] = None, target: Option[CivilEntityRef] = None,
  accepted: Boolean = false, reason: CivilArrestReason = CivilArrestReason.NoTarget, releaseTick: Option[Long] = None,
  confrontationUntilTick: Option[Long] = None)

final case class CivilPoliceReplyRoute(police: CivilEntityRef, requestId: Long, requestSeq: Long)
final case class CivilPendingArrest(arrestId: String, target: CivilEntityRef, nodeId: Long, durationTicks: Long,
  beganTick: Long, replies: List[CivilPoliceReplyRoute], confrontationTicks: Long = 0)
final case class CivilPoliceOperation(requestId: Long, pendingArrestId: Option[String] = None,
  outcome: Option[CivilArrestOutcome] = None, busyUntilTick: Option[Long] = None)
final case class CivilCustody(arrestId: String, target: CivilEntityRef, beganTick: Long, releaseTick: Long)
