package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*

object SpatialDomainOccupancy {
  def effective(state: SpatialLinkState): SpatialSnapshot = state.snapshot.copy(placements =
    state.snapshot.placements ++ state.vehicleOccupancy ++ state.reservations.map(_.placement) ++
      state.records.filter(_.status == SpatialWalkStatus.Transferring).flatMap(_.placement))

  def actual(state: SpatialLinkState, resolved: SpatialSnapshot, entities: Set[SpatialEntityRef]): SpatialSnapshot =
    resolved.copy(placements = resolved.placements.filter(p => entities(p.entity)))

  def ownsPosition(record: SpatialWalkRecord): Boolean =
    record.status == SpatialWalkStatus.Started || record.status == SpatialWalkStatus.AtBoundary || record.status == SpatialWalkStatus.Holding
}
