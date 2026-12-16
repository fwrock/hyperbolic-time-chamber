package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*

final case class HarCivilPerceptionConfig(resistance: Double) {
  require(resistance.isFinite && resistance >= 0, "invalid HAR observed resistance")
}
final case class HarCivilSignalFrame(fromTick: Long, status: HarCivilSignalStatus,
  mode: Option[HarMode] = None, resistance: Option[Double] = None, social: Option[HarSocialSignal] = None)
final case class HarPolicePerceptionPending(team: CivilEntityRef, requestSeq: Long,
  spatial: PendingSpatialObservation, visible: Vector[SpatialPlacement] = Vector.empty,
  signals: Vector[HarCivilSignalReply] = Vector.empty, queryingCivilians: Boolean = false)
final case class HarPolicePerceptionState(sequence: Long = 0, pending: Option[HarPolicePerceptionPending] = None,
  positions: Vector[HarOfficerPhysicalSample] = Vector.empty)
final case class HarTeamObservationRound(asOfTick: Long, received: Vector[String] = Vector.empty)
final case class HarTeamSampleRoute(worker: CivilEntityRef, request: HarCaptureSampleRequest, requestSeq: Long)

object HarPerceptionProtocol {
  val DomainReplyKind = "HarNativeSpatialReply"
  val SignalReplyKind = "HarCivilSignalReply"
  val OfficerReplyKind = "HarOfficerObservationReply"
  def domainKey(id: Long, d: SpatialDomainRef): String = s"har-domain:$id:${d.kind}:${d.id}"
  def civilianKey(id: Long, r: CivilEntityRef): String = s"har-signal:$id:${r.key}"
  def officerKey(at: Long, r: CivilEntityRef): String = s"har-officer:$at:${r.key}"
}
