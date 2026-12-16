package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig
import org.interscity.htc.model.disruption.OwnedDisruptionReason

final case class CivilEnvironmentRef(id: Long, actorType: CreationTypeEnum = CreationTypeEnum.LoadBalancedDistributed)

final case class CivilNeighborhoodObservation(tick: Long, nodeId: Long, otherActiveCitizens: Int, police: Int, legitimacy: Double,
  lemos: Option[org.interscity.htc.model.civil.behavior.lemos.LemosObservation] = None) {
  require(tick >= 0 && otherActiveCitizens >= 0 && police >= 0, "invalid civil observation counts or time")
  require(EpsteinConfig.unitInterval(legitimacy), "civil legitimacy must be in [0,1]")
}

final case class CivilPendingPerception(requestId: Long, nodeId: Long, tick: Long)

final case class CivilPresence(tick: Long = -1L, nodeId: Long, status: CivilStatus = CivilStatus.Inactive,
  stationary: Boolean = true, phase: ParticipationPhase = ParticipationPhase.Routine,
  behavior: CivilBehaviorKind = CivilBehaviorKind.Scheduled) {
  require(tick >= -1L, "civil presence time must be nonnegative or -1 for initial state")
}

final case class CivilPoliceDeployment(nodeId: Long, count: Int, beginTick: Long = 0L, endTick: Long = Long.MaxValue) {
  require(count >= 0 && beginTick >= 0 && endTick > beginTick, "invalid civil police deployment")
}

final case class CivilLegitimacyChange(tick: Long, value: Double) {
  require(tick >= 0 && EpsteinConfig.unitInterval(value), "invalid civil legitimacy change")
}

final case class CivilNodeNeighborhood(
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Long])
  nodes: List[Long] = Nil
)

final case class CivilEnvironmentState(
  startTick: Long = 0L,
  scheduleOnTimeManager: Boolean = false,
  legitimacy: Double = 0.8,
  legitimacyChanges: List[CivilLegitimacyChange] = Nil,
  policeDeployments: List[CivilPoliceDeployment] = Nil,
  neighborhoods: Map[String, CivilNodeNeighborhood] = Map.empty,
  members: Map[String, List[CivilPresence]] = Map.empty,
  arrestsEnabled: Boolean = false,
  policeMembers: Map[String, List[CivilPresence]] = Map.empty,
  memberRefs: Map[String, CivilEntityRef] = Map.empty,
  arrestSequence: Long = 0L,
  pendingArrests: Map[String, CivilPendingArrest] = Map.empty,
  policeOperations: Map[String, CivilPoliceOperation] = Map.empty,
  custody: Map[String, CivilCustody] = Map.empty,
  roadCoupling: Option[CivilRoadConfig] = None,
  roadRules: Map[String, CivilRoadRuleState] = Map.empty,
  roadPending: Map[String, CivilRoadPending] = Map.empty,
  roadApplied: Map[String, CivilRoadApplied] = Map.empty,
  roadRejections: Map[String, OwnedDisruptionReason] = Map.empty,
  protestCoupling: Option[CivilProtestConfig] = None,
  protestPublications: Map[String, CivilProtestPublication] = Map.empty,
  protestNextTick: Option[Long] = None,
  lemosGlobalSnapshot: Option[org.interscity.htc.model.civil.behavior.lemos.LemosPopulationSnapshot] = None,
  harTeams: Map[String, HarRegisteredTeam] = Map.empty,
  harClaims: Map[String, HarCaptureClaim] = Map.empty,
  harClaimReceipts: Map[String, HarClaimReceipt] = Map.empty,
  harCaptureAuthorizations: Map[String, HarCaptureClaim] = Map.empty,
  harCapturedTargets: Map[String, HarCaptureClaim] = Map.empty
) extends BaseState(startTick = startTick, scheduleOnTimeManager = scheduleOnTimeManager) {
  require(EpsteinConfig.unitInterval(legitimacy), "civil legitimacy must be in [0,1]")
  require(legitimacyChanges.map(_.tick).distinct.size == legitimacyChanges.size, "duplicate civil legitimacy change tick")
  require(neighborhoods.keys.forall(_.toLongOption.nonEmpty), "civil neighborhood keys must be node IDs")
  require(members.values.forall(h => h.size <= 2 && h.map(_.tick) == h.map(_.tick).distinct.sorted.reverse),
    "civil presence histories must contain at most two distinct ticks, newest first")
}
