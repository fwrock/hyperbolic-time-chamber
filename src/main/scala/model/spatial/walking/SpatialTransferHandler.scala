package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*

/** Local decisions only: a destination never queries the source in order to answer it. */
final class SpatialTransferHandler(
  domainFn: () => SpatialDomainRef, tickFn: () => Long,
  kernelFn: SpatialLinkState => SpatialOccupancy,
  validRouteFn: (SpatialLinkState, BeginSpatialWalk, SpatialEntityRef) => Boolean,
  passageRetryFn: BeginSpatialWalk => Option[Long],
  requestFn: (SpatialDomainRef, SpatialTransferMessage) => Unit,
  sendFn: (Long, String, AnyRef, String) => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  private def section(record: SpatialWalkRecord): Int = record.begin.map(_.sectionIndex).getOrElse(-1)
  private def replace(state: SpatialLinkState, record: SpatialWalkRecord): SpatialLinkState =
    state.copy(records = (state.records.filterNot(_.entity == record.entity) :+ record)
      .sortBy(r => (r.entity.classType, r.entity.id)))

  private def answer(pending: PendingSpatialTransfer, status: SpatialTransferStatus, retry: Option[Long] = None): Unit =
    sendFn(pending.peer.id, pending.peer.shard,
      SpatialTransferReply(pending.message.key, pending.message.phase, status, pending.requestSeq, retry),
      SpatialWalkEventType.SpatialTransferReply.toString)

  def reject(pending: PendingSpatialTransfer, status: SpatialTransferStatus): Unit = answer(pending, status)

  private def report(key: SpatialTransferKey, label: String): Unit = reportFn(Map(
    "person_id" -> key.entity.id.toString, "class_type" -> key.entity.classType,
    "generation" -> key.generation, "source_section" -> key.sourceSection,
    "source_revision" -> key.sourceRevision, "source_kind" -> key.source.kind.toString,
    "source_id" -> key.source.id.toString, "target_kind" -> key.target.kind.toString,
    "target_id" -> key.target.id.toString, "tick" -> tickFn()), label)

  def startReady(state: SpatialLinkState): SpatialLinkState = state.records.foldLeft(state) { (s, record) =>
    if (record.status != SpatialWalkStatus.AtBoundary || record.outgoingTransfer.nonEmpty ||
      record.transferRetryAt.exists(_ > tickFn())) s
    else {
      val begin = record.begin.get
      val target = begin.route.sections(begin.sectionIndex + 1).domain
      val key = SpatialTransferKey(record.entity, record.generation, begin.sectionIndex,
        record.placement.get.revision, domainFn(), target)
      requestFn(target, ReserveSpatialTransfer(key, begin.copy(sectionIndex = begin.sectionIndex + 1),
        record.placement.get, record.distanceMeters, record.replyShard, s.config.topologyId, s.config.topologySha256))
      report(key, "spatial_transfer_requested")
      replace(s, record.copy(outgoingTransfer = Some(SpatialOutgoingTransfer(key, SpatialTransferPhase.Reserve)), transferRetryAt = None))
    }
  }

  def process(state: SpatialLinkState, pending: PendingSpatialTransfer): SpatialLinkState = pending.message match {
    case offer: ReserveSpatialTransfer => reserve(state, pending, offer)
    case commit: CommitSpatialTransfer => commitReservation(state, pending, commit)
    case reply: SpatialTransferReply => consume(state, reply)
  }

  private def reserve(state: SpatialLinkState, pending: PendingSpatialTransfer, offer: ReserveSpatialTransfer): SpatialLinkState = {
    val key = offer.key
    val previous = state.records.find(_.entity == key.entity)
    val reserved = state.reservations.find(_.offer.key.entity == key.entity)
    val index = offer.begin.sectionIndex
    def reject(status: SpatialTransferStatus, retry: Option[Long] = None): SpatialLinkState = { answer(pending, status, retry); state }
    if (previous.exists(r => r.generation == key.generation && r.status == SpatialWalkStatus.Cancelled))
      return reject(SpatialTransferStatus.Cancelled)
    if (previous.exists(r => r.generation > key.generation || (r.generation == key.generation && section(r) > index)))
      return reject(SpatialTransferStatus.Stale)
    if (previous.exists(_.incomingTransfer.contains(key))) return reject(SpatialTransferStatus.Committed)
    if (reserved.exists(_.offer == offer)) return reject(SpatialTransferStatus.Reserved)
    if (reserved.nonEmpty || previous.exists(r => SpatialDomainOccupancy.ownsPosition(r) || r.status == SpatialWalkStatus.Transferring))
      return reject(SpatialTransferStatus.Occupied, Some(Math.addExact(tickFn(), 1L)))
    val sourceIndex = key.sourceSection
    val sections = offer.begin.route.sections
    val wellFormed = key.target == domainFn() && key.generation == offer.begin.generation && index == sourceIndex + 1 &&
      sections.lift(sourceIndex).exists(s => s.domain == key.source && s.points.last == offer.sourcePlacement.footprint.pose.position) &&
      sections.lift(index).exists(_.domain == key.target) && offer.sourcePlacement.entity == key.entity &&
      offer.sourcePlacement.revision == key.sourceRevision && offer.sourcePlacement.footprint.isInstanceOf[PedestrianFootprint] &&
      offer.distanceMeters.isFinite && offer.distanceMeters >= 0.0 && offer.topologyId == state.config.topologyId &&
      offer.topologySha256 == state.config.topologySha256 &&
      previous.forall(r => r.generation != key.generation || r.begin.forall(_.route == offer.begin.route))
    if (!wellFormed || !validRouteFn(state, offer.begin, key.entity)) return reject(SpatialTransferStatus.InvalidRoute)
    val identities = (state.records.map(_.entity) ++ state.reservations.map(_.offer.key.entity)).toSet
    if (!identities(key.entity) && identities.size >= state.config.maxEntities) return reject(SpatialTransferStatus.BudgetExceeded)
    passageRetryFn(offer.begin) match {
      case Some(next) => return reject(SpatialTransferStatus.SignalClosed, Some(math.max(Math.addExact(tickFn(), 1L), next)))
      case None => ()
    }
    val placement = SpatialPlacement(key.entity, PedestrianFootprint(Pose2(sections(index).points.head)),
      Math.addExact(key.sourceRevision, 1L))
    kernelFn(state).add(SpatialDomainOccupancy.effective(state), placement) match {
      case Left(failure) => reject(if (failure.reason == SpatialRejection.Occupied) SpatialTransferStatus.Occupied
        else SpatialTransferStatus.InvalidRoute, Some(Math.addExact(tickFn(), 1L)))
      case Right(_) =>
        answer(pending, SpatialTransferStatus.Reserved)
        report(key, "spatial_transfer_reserved")
        state.copy(reservations = state.reservations :+ SpatialTransferReservation(offer, placement))
    }
  }

  private def commitReservation(state: SpatialLinkState, pending: PendingSpatialTransfer, commit: CommitSpatialTransfer): SpatialLinkState = {
    val key = commit.key
    val previous = state.records.find(_.entity == key.entity)
    if (previous.exists(r => r.generation == key.generation && r.status == SpatialWalkStatus.Cancelled)) {
      answer(pending, SpatialTransferStatus.Cancelled); return state
    }
    if (previous.exists(_.incomingTransfer.contains(key))) { answer(pending, SpatialTransferStatus.Committed); return state }
    state.reservations.find(_.offer.key == key) match {
      case None => answer(pending, SpatialTransferStatus.Stale); state
      case Some(reservation) =>
        val withoutReservation = state.copy(reservations = state.reservations.filterNot(_.offer.key == key))
        val result = kernelFn(state).add(SpatialDomainOccupancy.effective(withoutReservation), reservation.placement)
        require(result.isRight, "a granted spatial reservation lost its physical entry cell")
        val entities = state.snapshot.placements.map(_.entity).toSet + key.entity
        val snapshot = SpatialDomainOccupancy.actual(state, result.toOption.get, entities)
        val offer = reservation.offer
        val bridge = offer.sourcePlacement.footprint.pose.position.distance(reservation.placement.footprint.pose.position)
        val distance = offer.distanceMeters + bridge
        val record = SpatialWalkRecord(key.entity, key.generation, offer.personShard, Some(offer.begin),
          SpatialWalkStatus.Started, Some(reservation.placement), distance,
          nextPoint = if (offer.begin.route.sections(offer.begin.sectionIndex).points.size == 1) 0 else 1,
          admittedTick = tickFn(), incomingTransfer = Some(key))
        answer(pending, SpatialTransferStatus.Committed)
        sendFn(key.entity.id, offer.personShard, SpatialWalkUpdate(key.generation, reservation.placement, distance,
          false, tickFn(), offer.begin.sectionIndex), SpatialWalkEventType.SpatialWalkUpdate.toString)
        report(key, "spatial_transfer_committed")
        replace(withoutReservation.copy(snapshot = snapshot), record)
    }
  }

  private def consume(state: SpatialLinkState, reply: SpatialTransferReply): SpatialLinkState = {
    val record = state.records.find(r => r.entity == reply.key.entity &&
      r.outgoingTransfer.contains(SpatialOutgoingTransfer(reply.key, reply.phase)))
    record match {
      case None => state
      case Some(old) =>
        reply.status match {
          case SpatialTransferStatus.Occupied | SpatialTransferStatus.SignalClosed if reply.phase == SpatialTransferPhase.Reserve =>
            replace(state, old.copy(outgoingTransfer = None, transferRetryAt =
              Some(math.max(Math.addExact(tickFn(), 1L), reply.retryAt.getOrElse(0L)))))
          case SpatialTransferStatus.Reserved if reply.phase == SpatialTransferPhase.Reserve =>
            requestFn(reply.key.target, CommitSpatialTransfer(reply.key))
            report(reply.key, "spatial_transfer_departed")
            replace(state.copy(snapshot = kernelFn(state).remove(state.snapshot, old.entity)),
              old.copy(status = SpatialWalkStatus.Transferring,
                outgoingTransfer = Some(SpatialOutgoingTransfer(reply.key, SpatialTransferPhase.Commit))))
          case SpatialTransferStatus.Committed =>
            report(reply.key, "spatial_transfer_released")
            replace(state.copy(snapshot = kernelFn(state).remove(state.snapshot, old.entity)),
              old.copy(status = SpatialWalkStatus.Transferred, outgoingTransfer = None, transferRetryAt = None))
          case SpatialTransferStatus.Cancelled =>
            replace(state.copy(snapshot = kernelFn(state).remove(state.snapshot, old.entity)),
              old.copy(status = SpatialWalkStatus.Cancelled, outgoingTransfer = None, transferRetryAt = None))
          case other => throw new IllegalStateException(s"Spatial transfer rejected ($other): ${reply.key}")
        }
    }
  }
}
