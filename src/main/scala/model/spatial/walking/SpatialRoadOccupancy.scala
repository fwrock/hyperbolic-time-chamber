package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*

/** Front positions grow along +x; width is an explicit scenario proxy for supported cars. */
final case class SpatialRoadConfig(origin: Point2, vehicleWidthMeters: Double) {
  require(vehicleWidthMeters.isFinite && vehicleWidthMeters > 0, "invalid spatial vehicle width")
}
final case class SpatialRoadBarrier(fromMeters: Double, toMeters: Double)

object SpatialRoadOccupancy {
  def footprint(road: SpatialRoadConfig, length: Double, front: Double, size: Double): Option[VehicleFootprint] = {
    require(front.isFinite && front >= 0 && front <= length && size.isFinite && size > 0,
      "invalid spatial vehicle position or length")
    val rear = math.max(0.0, front - size)
    Option.when(front > rear)(VehicleFootprint(Pose2(Point2(road.origin.x + (rear + front) / 2,
      road.origin.y)), front - rear, road.vehicleWidthMeters))
  }

  def validate(topology: SpatialTopology, domain: SpatialDomainRef, road: SpatialRoadConfig, length: Double): Unit = {
    val full = footprint(road, length, length, length).get
    val kernel = new SpatialOccupancy(topology, Some(domain))
    require(kernel.footprintCells(full).isRight, "spatial road corridor is not fully covered by its link domain")
  }

  def pedestrianCells(state: SpatialLinkState, topology: SpatialTopology, tick: Long): Set[SpatialCellId] = {
    val positions = (state.snapshot.placements ++ state.reservations.map(_.placement) ++
      state.records.filter(_.status == SpatialWalkStatus.Transferring).flatMap(_.placement))
      .flatMap(p => topology.cellAt(p.footprint.pose.position).map(_.id)).toSet
    positions ++ (if (state.snapshot.tick == tick) state.sweptPedestrianCells else Vector.empty)
  }

  def barriers(state: SpatialLinkState, topology: SpatialTopology, length: Double, tick: Long): Vector[SpatialRoadBarrier] =
    state.config.road.toVector.flatMap { road =>
      val low = road.origin.y - road.vehicleWidthMeters / 2
      val high = road.origin.y + road.vehicleWidthMeters / 2
      val intervals = pedestrianCells(state, topology, tick).toVector.flatMap { id =>
        val area = topology.grid.area(id).bounds
        val from = math.max(0.0, area.minX - road.origin.x)
        val to = math.min(length, area.maxX - road.origin.x)
        Option.when(area.maxY > low && area.minY < high && from < to)(SpatialRoadBarrier(from, to))
      }.sortBy(b => (b.fromMeters, b.toMeters))
      intervals.foldLeft(Vector.empty[SpatialRoadBarrier]) { (merged, b) =>
        merged.lastOption match {
          case Some(old) if old.toMeters >= b.fromMeters => merged.init :+ old.copy(toMeters = math.max(old.toMeters, b.toMeters))
          case _ => merged :+ b
        }
      }
    }

  def entryAllowed(state: SpatialLinkState, topology: SpatialTopology, length: Double, front: Double, size: Double,
                   meso: Boolean, tick: Long): Boolean = {
    if (state.config.road.isEmpty) return true
    val occupied = pedestrianCells(state, topology, tick)
    if (meso) barriers(state, topology, length, tick).isEmpty
    else footprint(state.config.road.get, length, front, size).forall { f =>
      new SpatialOccupancy(topology).footprintCells(f).toOption.exists(_.intersect(occupied).isEmpty)
    }
  }
}
