package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*

/** A whole crossing corridor is reserved before the native connector receives a vehicle. */
final case class SpatialJunctionPassage(connectorLinkId: Long, envelope: VehicleFootprint)

object SpatialJunctionOccupancy {
  def validate(config: SpatialLinkConfig, topology: SpatialTopology, domain: SpatialDomainRef): Unit = {
    val solver = new SpatialOccupancy(topology, Some(domain))
    config.junction.foreach(p => require(solver.footprintCells(p.envelope).isRight,
      s"junction passage ${p.connectorLinkId} is outside its node domain"))
  }

  def reservations(config: SpatialLinkConfig, occupied: Long => Int): Vector[SpatialPlacement] =
    config.junction.filter(p => occupied(p.connectorLinkId) > 0).map(p =>
      SpatialPlacement(SpatialEntityRef("spatial.junction-reservation", p.connectorLinkId), p.envelope))

  def canReserve(state: SpatialLinkState, topology: SpatialTopology, connector: Long, occupied: Long => Int,
                 tick: Long): Boolean = {
    val passage = state.config.junction.find(_.connectorLinkId == connector)
    passage.exists { p =>
      val solver = new SpatialOccupancy(topology)
      val cells = solver.footprintCells(p.envelope).toOption.get
      val pedestrians = SpatialRoadOccupancy.pedestrianCells(state, topology, tick)
      val other = reservations(state.config, occupied).flatMap(r => solver.footprintCells(r.footprint).toOption.get).toSet
      cells.intersect(pedestrians ++ other).isEmpty
    }
  }
}
