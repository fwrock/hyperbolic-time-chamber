package org.interscity.htc.model.spatial.walking

import com.fasterxml.jackson.annotation.{JsonSubTypes, JsonTypeInfo}
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*

final case class SpatialWalkSection(domain: SpatialDomainRef, points: Vector[Point2]) {
  require(points.nonEmpty && points.sliding(2).filter(_.size == 2).forall(p => p.head != p.last), "invalid spatial walking section")
}

final case class SpatialWalkRoute(linkId: Long, points: Vector[Point2], speedMetersPerSecond: Double,
  continuation: Vector[SpatialWalkSection] = Vector.empty,
  originDomain: Option[SpatialDomainRef] = None, holdAtDestination: Boolean = false) {
  require(points.nonEmpty && points.size <= 256 && points.sliding(2).filter(_.size == 2).forall(p => p.head != p.last),
    "physical walking needs at least two distinct consecutive metric points")
  require(speedMetersPerSecond.isFinite && speedMetersPerSecond > 0, "invalid physical walking speed")
  require(continuation.size <= 62, "walking route exceeds its section budget")
  require(continuation.zipWithIndex.forall { case (s, i) =>
    s.domain.kind == (if ((i + (if (firstDomain.kind == SpatialDomainKind.Node) 1 else 0)) % 2 == 0) SpatialDomainKind.Node else SpatialDomainKind.Link)
  }, "walking continuation must alternate node and link")
  require(points.size + continuation.map(_.points.size).sum <= 256, "physical walking route exceeds its point budget")
  @com.fasterxml.jackson.annotation.JsonIgnore
  def sections: Vector[SpatialWalkSection] = SpatialWalkSection(firstDomain, points) +: continuation
  @com.fasterxml.jackson.annotation.JsonIgnore
  def firstDomain: SpatialDomainRef = originDomain.getOrElse(SpatialDomainRef(SpatialDomainKind.Link, linkId))
}

enum SpatialWalkEventType {
  case SpatialWalkCommand, SpatialWalkReply, SpatialWalkUpdate, SpatialTransferRequest, SpatialTransferReply
  case SpatialHoldMoveReply
}

enum SpatialWalkStatus {
  case Started, Completed, Cancelled, Occupied, Disabled, InvalidRoute, StaleGeneration, BudgetExceeded
  case AtBoundary, Transferring, Transferred, Holding, StaleRevision
}

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes(Array(
  new JsonSubTypes.Type(value = classOf[BeginSpatialWalk], name = "begin"),
  new JsonSubTypes.Type(value = classOf[CancelSpatialWalk], name = "cancel"),
  new JsonSubTypes.Type(value = classOf[MoveSpatialHold], name = "moveHold")
))
sealed trait SpatialWalkCommand { def generation: Long }
final case class BeginSpatialWalk(generation: Long, originNodeId: Long, destinationNodeId: Long,
  route: SpatialWalkRoute, sectionIndex: Int = 0) extends SpatialWalkCommand {
  require(generation > 0, "physical walking requires a positive generation")
  require(sectionIndex >= 0 && sectionIndex < route.sections.size, "invalid physical walking section index")
}
final case class CancelSpatialWalk(generation: Long) extends SpatialWalkCommand {
  require(generation > 0, "physical walking requires a positive generation")
}

/** A single physical interval within an occupied activity; never transfers domains. */
final case class MoveSpatialHold(generation: Long, motionId: Long, expectedRevision: Long,
  target: Point2, maxDistanceMeters: Double) extends SpatialWalkCommand {
  require(generation > 0 && motionId > 0 && expectedRevision >= 0, "invalid held movement identity")
  require(maxDistanceMeters.isFinite && maxDistanceMeters > 0, "invalid held movement distance")
}
final case class SpatialHoldMoveReply(generation: Long, motionId: Long, requestSeq: Long,
  status: SpatialWalkStatus, placement: Option[SpatialPlacement], distanceMeters: Double, tick: Long)
final case class SpatialHoldMoveResult(command: MoveSpatialHold, status: SpatialWalkStatus,
  placement: Option[SpatialPlacement], distanceMeters: Double, tick: Long)

final case class SpatialWalkReply(generation: Long, requestSeq: Long, status: SpatialWalkStatus,
  placement: Option[SpatialPlacement], distanceMeters: Double, tick: Long, retryAt: Option[Long] = None)
final case class SpatialWalkUpdate(generation: Long, placement: SpatialPlacement,
  distanceMeters: Double, completed: Boolean, tick: Long, sectionIndex: Int = 0)

final case class SpatialLinkConfig(topologyId: String, topologySha256: String, maxEntities: Int = 10000,
  maxPendingCommands: Int = 20000, road: Option[SpatialRoadConfig] = None,
  junction: Vector[SpatialJunctionPassage] = Vector.empty) {
  require(topologyId.matches("[A-Za-z0-9_-]+"), "invalid spatial topology resource ID")
  require(topologySha256.matches("[0-9a-f]{64}"), "physical walking requires a pinned topology SHA-256")
  require(maxEntities > 0 && maxPendingCommands > 0, "spatial command and identity budgets must be positive")
  require(road.isEmpty || junction.isEmpty, "spatial road and junction configuration must belong to separate domains")
  require(junction.map(_.connectorLinkId).distinct.size == junction.size, "duplicate spatial junction connector")
}

final case class PendingSpatialWalk(entity: SpatialEntityRef, replyShard: String, requestSeq: Long,
  receivedTick: Long, command: SpatialWalkCommand)
final case class SpatialWalkRecord(entity: SpatialEntityRef, generation: Long, replyShard: String,
  begin: Option[BeginSpatialWalk], status: SpatialWalkStatus, placement: Option[SpatialPlacement],
  distanceMeters: Double = 0.0, nextPoint: Int = 1, admittedTick: Long = 0L,
  incomingTransfer: Option[SpatialTransferKey] = None, outgoingTransfer: Option[SpatialOutgoingTransfer] = None,
  transferRetryAt: Option[Long] = None, lastHoldMove: Option[SpatialHoldMoveResult] = None)
final case class SpatialLinkState(config: SpatialLinkConfig, snapshot: SpatialSnapshot = SpatialSnapshot(),
  records: Vector[SpatialWalkRecord] = Vector.empty, pending: Vector[PendingSpatialWalk] = Vector.empty,
  reservations: Vector[SpatialTransferReservation] = Vector.empty,
  pendingTransfers: Vector[PendingSpatialTransfer] = Vector.empty,
  signalHistory: Vector[SpatialSignalObservation] = Vector.empty,
  vehicleOccupancy: Vector[SpatialPlacement] = Vector.empty,
  sweptPedestrianCells: Vector[SpatialCellId] = Vector.empty,
  perceptionHistory: Vector[SpatialPerceptionFrame] = Vector.empty) {
  def interned: SpatialLinkState = {
    import org.interscity.htc.core.util.str.StringPool
    def entity(e: SpatialEntityRef): SpatialEntityRef = e.copy(classType = StringPool.intern(e.classType))
    def placement(p: SpatialPlacement): SpatialPlacement = p.copy(entity = entity(p.entity))
    copy(config = config.copy(topologyId = StringPool.intern(config.topologyId),
      topologySha256 = StringPool.intern(config.topologySha256)),
      snapshot = snapshot.copy(placements = snapshot.placements.map(placement)),
      perceptionHistory = perceptionHistory.map(f => f.copy(placements = f.placements.map(placement))),
      vehicleOccupancy = vehicleOccupancy.map(placement),
      records = records.map(r => r.copy(entity = entity(r.entity), replyShard = StringPool.intern(r.replyShard),
        placement = r.placement.map(placement), lastHoldMove = r.lastHoldMove.map(m => m.copy(placement = m.placement.map(placement))))),
      pending = pending.map(p => p.copy(entity = entity(p.entity), replyShard = StringPool.intern(p.replyShard))),
      reservations = reservations.map(r => r.copy(offer = r.offer.copy(personShard = StringPool.intern(r.offer.personShard)))),
      pendingTransfers = pendingTransfers.map(p => p.copy(peer = p.peer.copy(
        classType = StringPool.intern(p.peer.classType), shard = StringPool.intern(p.peer.shard)))))
  }
}

final case class SpatialPersonWalk(generation: Long, begin: BeginSpatialWalk, started: Boolean = false,
  retryAt: Option[Long] = None, placement: Option[SpatialPlacement] = None,
  distanceMeters: Double = 0.0, observedTick: Long = -1L, sectionIndex: Int = 0) {
  require(generation == begin.generation, "physical walking generation mismatch")
}

final case class SpatialActivityHold(domain: SpatialDomainRef, generation: Long, placement: SpatialPlacement)

object SpatialPersonWalking {
  def reply(state: SpatialPersonWalk, value: SpatialWalkReply): SpatialPersonWalk = {
    require(value.generation == state.generation, "reply belongs to another physical walk")
    state.copy(started = value.status == SpatialWalkStatus.Started, retryAt = value.retryAt,
      placement = value.placement, distanceMeters = value.distanceMeters, observedTick = value.tick)
  }

  def update(state: SpatialPersonWalk, value: SpatialWalkUpdate): Option[SpatialPersonWalk] =
    Option.when(state.started && value.generation == state.generation && value.tick > state.observedTick &&
      value.sectionIndex >= state.sectionIndex && value.sectionIndex <= state.sectionIndex + 1 &&
      value.sectionIndex < state.begin.route.sections.size &&
      (!value.completed || value.sectionIndex == state.begin.route.sections.size - 1) &&
      value.distanceMeters.isFinite && value.distanceMeters >= state.distanceMeters &&
      state.placement.forall(p => value.placement.entity == p.entity && value.placement.revision >= p.revision))(
      state.copy(placement = Some(value.placement), distanceMeters = value.distanceMeters, observedTick = value.tick,
        sectionIndex = value.sectionIndex))
}
