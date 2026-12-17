package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*

enum SpatialObservationStatus {
  case Complete, Disabled, HistoryUnavailable, BudgetExceeded, InvalidObserver, Inconsistent
}
final case class SpatialVisionConfig(topology: SpatialLinkConfig, rangeMeters: Double = 7,
  maxDomains: Int = 64, maxEntities: Int = 10000, maxCells: Int = 100000) {
  require(rangeMeters.isFinite && rangeMeters >= 0, "invalid vision range")
  require(maxDomains > 0 && maxEntities > 0 && maxCells > 0, "invalid vision budget")
}
final case class SpatialPerceptionFrame(fromTick: Long, untilTick: Long, placements: Vector[SpatialPlacement])
final case class SpatialDomainObservationRequest(observationId: Long, asOfTick: Long, observer: SpatialEntityRef,
  origin: Point2, rangeMeters: Double, maxEntities: Int, topologySha256: String) {
  require(observationId > 0 && asOfTick >= 0 && rangeMeters.isFinite && rangeMeters >= 0 && maxEntities > 0,
    "invalid spatial observation request")
}
final case class SpatialDomainObservationReply(observationId: Long, requestSeq: Long, domain: SpatialDomainRef,
  asOfTick: Long, status: SpatialObservationStatus, placements: Vector[SpatialPlacement])
final case class SpatialObservation(observationId: Long, asOfTick: Long, status: SpatialObservationStatus,
  origin: Point2, visible: Vector[SpatialPlacement])
final case class PendingSpatialObservation(id: Long, asOfTick: Long, observer: SpatialEntityRef,
  origin: Point2, originDomain: SpatialDomainRef, config: SpatialVisionConfig,
  domains: Vector[SpatialDomainRef], replies: Vector[SpatialDomainObservationReply] = Vector.empty)

/** Queries authoritative walking/held bodies, including static items; reservations and projected vehicles are excluded. */
object SpatialPerception {
  val RequestKind = "SpatialDomainObservationRequest"
  val ReplyKind = "SpatialDomainObservationReply"
  def key(id: Long, domain: SpatialDomainRef): String = s"spatial-observe:$id:${domain.kind}:${domain.id}"
  def placements(state: SpatialLinkState): Vector[SpatialPlacement] =
    state.records.filter(SpatialDomainOccupancy.ownsPosition).flatMap(_.placement)
  def checkpoint(state: SpatialLinkState, tick: Long): SpatialLinkState = {
    if (tick <= state.snapshot.tick) state
    else state.copy(perceptionHistory = (SpatialPerceptionFrame(state.snapshot.tick, tick - 1, placements(state)) +:
      state.perceptionHistory).take(2))
  }
  def domainReply(state: Option[SpatialLinkState], domain: SpatialDomainRef,
    query: SpatialDomainObservationRequest, requestSeq: Long, tick: Long): SpatialDomainObservationReply = {
    def result(status: SpatialObservationStatus, values: Vector[SpatialPlacement] = Vector.empty) =
      SpatialDomainObservationReply(query.observationId, requestSeq, domain, query.asOfTick, status, values)
    state match {
      case None => result(SpatialObservationStatus.Disabled)
      case Some(s) if query.topologySha256 != s.config.topologySha256 => result(SpatialObservationStatus.Inconsistent)
      case Some(s) =>
        val frame = if (query.asOfTick >= tick) None
          else if (s.snapshot.tick <= query.asOfTick) Some(placements(s))
          else s.perceptionHistory.find(f => f.fromTick <= query.asOfTick && query.asOfTick <= f.untilTick).map(_.placements)
        frame match {
          case None => result(SpatialObservationStatus.HistoryUnavailable)
          case Some(values) =>
            val nearby = values.filter(_.footprint.pose.position.distance(query.origin) <= query.rangeMeters)
            if (nearby.size > query.maxEntities) result(SpatialObservationStatus.BudgetExceeded)
            else result(SpatialObservationStatus.Complete, nearby)
        }
    }
  }

  def prepare(id: Long, tick: Long, observer: SpatialEntityRef, origin: Point2, config: SpatialVisionConfig,
    topology: SpatialTopology): Either[SpatialObservationStatus, PendingSpatialObservation] = {
    if (tick <= 0 || topology.cellAt(origin).isEmpty) return Left(SpatialObservationStatus.InvalidObserver)
    val bounds = Bounds2(origin.x - config.rangeMeters, origin.y - config.rangeMeters,
      origin.x + config.rangeMeters, origin.y + config.rangeMeters)
    val cells = topology.cellsWithin(bounds).take(config.maxCells + 1).toVector
    val domains = cells.map(_.owner).distinct.sortBy(d => (d.kind.toString, d.id))
    if (cells.size > config.maxCells || domains.size > config.maxDomains) Left(SpatialObservationStatus.BudgetExceeded)
    else Right(PendingSpatialObservation(id, tick - 1, observer, origin, topology.cellAt(origin).get.owner, config, domains))
  }

  def finish(pending: PendingSpatialObservation, topology: SpatialTopology): SpatialObservation = {
    def result(status: SpatialObservationStatus, visible: Vector[SpatialPlacement] = Vector.empty) =
      SpatialObservation(pending.id, pending.asOfTick, status, pending.origin, visible)
    if (pending.replies.map(_.domain).toSet != pending.domains.toSet ||
        pending.replies.map(_.domain).distinct.size != pending.replies.size ||
        pending.replies.exists(r => r.observationId != pending.id || r.asOfTick != pending.asOfTick))
      return result(SpatialObservationStatus.Inconsistent)
    val unavailable = pending.replies.find(_.status != SpatialObservationStatus.Complete)
    if (unavailable.nonEmpty) return result(unavailable.get.status)
    val values = pending.replies.flatMap(_.placements)
    if (pending.replies.exists(r => r.placements.exists(p =>
        !topology.cellAt(p.footprint.pose.position).exists(_.owner == r.domain))))
      return result(SpatialObservationStatus.Inconsistent)
    if (values.size > pending.config.maxEntities) return result(SpatialObservationStatus.BudgetExceeded)
    if (values.map(_.entity).distinct.size != values.size) return result(SpatialObservationStatus.Inconsistent)
    if (!pending.replies.find(_.domain == pending.originDomain).exists(_.placements.exists(p =>
        p.entity == pending.observer && p.footprint.pose.position == pending.origin)))
      return result(SpatialObservationStatus.InvalidObserver)
    val visibility = new SpatialVisibility(topology)
    result(SpatialObservationStatus.Complete, values.filter(p => p.entity != pending.observer &&
      visibility.visible(pending.origin, p.footprint.pose.position, pending.config.rangeMeters))
      .sortBy(p => (p.entity.classType, p.entity.id)))
  }
}
