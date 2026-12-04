package org.interscity.htc.model.civil.entity.event

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.civil.entity.state.*

enum CivilEventType:
  case ObserveCivilNeighborhood, CivilNeighborhoodObserved, CivilPresenceChanged
  case PolicePresenceChanged, RequestCivilArrest, CivilArrestResult, DetainCivilian, CivilDetentionReply, CivilCustodyReleased

final case class ObserveCivilNeighborhood(requestId: Long, nodeId: Long) extends BaseEventData
final case class CivilNeighborhoodObserved(requestId: Long, requestSeq: Long, observation: CivilNeighborhoodObservation) extends BaseEventData
final case class CivilPresenceChanged(nodeId: Long, status: CivilStatus, stationary: Boolean, phase: ParticipationPhase) extends BaseEventData
final case class PolicePresenceChanged(nodeId: Long, stationary: Boolean) extends BaseEventData
final case class RequestCivilArrest(requestId: Long, nodeId: Long, vision: PoliceVision,
  requireSameNode: Boolean, selection: PoliceTargetSelection, selectionSeed: Long, durationTicks: Long) extends BaseEventData {
  require(requestId > 0 && durationTicks > 0, "invalid arrest request")
}
final case class CivilArrestResult(requestId: Long, requestSeq: Long, outcome: CivilArrestOutcome) extends BaseEventData
final case class DetainCivilian(arrestId: String, nodeId: Long, durationTicks: Long) extends BaseEventData
final case class CivilDetentionReply(arrestId: String, requestSeq: Long, accepted: Boolean,
  reason: CivilArrestReason, releaseTick: Option[Long]) extends BaseEventData
final case class CivilCustodyReleased(arrestId: String) extends BaseEventData
