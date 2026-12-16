package org.interscity.htc.model.spatial.walking

import com.fasterxml.jackson.annotation.{JsonSubTypes, JsonTypeInfo}
import org.interscity.htc.model.spatial.*

enum SpatialTransferPhase { case Reserve, Commit }
enum SpatialTransferStatus { case Reserved, Committed, Occupied, SignalClosed, Cancelled, Stale, Disabled, InvalidRoute, BudgetExceeded }

final case class SpatialTransferKey(entity: SpatialEntityRef, generation: Long, sourceSection: Int,
  sourceRevision: Long, source: SpatialDomainRef, target: SpatialDomainRef) {
  require(generation > 0 && sourceSection >= 0 && sourceRevision >= 0, "invalid spatial transfer identity")
}

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes(Array(
  new JsonSubTypes.Type(value = classOf[ReserveSpatialTransfer], name = "reserve"),
  new JsonSubTypes.Type(value = classOf[CommitSpatialTransfer], name = "commit"),
  new JsonSubTypes.Type(value = classOf[SpatialTransferReply], name = "reply")
))
sealed trait SpatialTransferMessage { def key: SpatialTransferKey; def phase: SpatialTransferPhase }
final case class ReserveSpatialTransfer(key: SpatialTransferKey, begin: BeginSpatialWalk,
  sourcePlacement: SpatialPlacement, distanceMeters: Double, personShard: String,
  topologyId: String, topologySha256: String) extends SpatialTransferMessage {
  def phase: SpatialTransferPhase = SpatialTransferPhase.Reserve
}
final case class CommitSpatialTransfer(key: SpatialTransferKey) extends SpatialTransferMessage {
  def phase: SpatialTransferPhase = SpatialTransferPhase.Commit
}
final case class SpatialTransferReply(key: SpatialTransferKey, phase: SpatialTransferPhase,
  status: SpatialTransferStatus, requestSeq: Long, retryAt: Option[Long] = None) extends SpatialTransferMessage

final case class SpatialOutgoingTransfer(key: SpatialTransferKey, phase: SpatialTransferPhase)
final case class SpatialTransferReservation(offer: ReserveSpatialTransfer, placement: SpatialPlacement)
final case class SpatialTransferPeer(id: Long, classType: String, shard: String)
final case class PendingSpatialTransfer(peer: SpatialTransferPeer, requestSeq: Long, receivedTick: Long,
  message: SpatialTransferMessage)

final case class SpatialSignalObservation(originId: Long, effectiveTick: Long,
  allowed: Boolean, nextTick: Long, previousAllowed: Boolean, previousNextTick: Long) {
  def before(tick: Long): (Boolean, Long) =
    if (effectiveTick >= tick) (previousAllowed, previousNextTick) else (allowed, nextTick)
}

object SpatialTransferProtocol {
  def replyKind(phase: SpatialTransferPhase): String = s"spatial-transfer-${phase.toString}"
  def replyKey(key: SpatialTransferKey, phase: SpatialTransferPhase): String =
    s"spatial-transfer:${key.entity.classType}:${key.entity.id}:${key.generation}:${key.sourceSection}:${key.sourceRevision}:$phase"
}
