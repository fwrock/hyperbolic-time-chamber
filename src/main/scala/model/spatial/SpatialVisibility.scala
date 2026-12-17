package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*

final class SpatialVisibility(val topology: SpatialTopology) {
  def visible(from: Point2, to: Point2, rangeMeters: Double): Boolean = {
    require(rangeMeters.isFinite && rangeMeters >= 0.0, "vision range must be finite nonnegative metres")
    topology.cellAt(from).nonEmpty && topology.cellAt(to).nonEmpty &&
      from.distance(to) <= rangeMeters + topology.grid.toleranceMeters &&
      ConvexArea.segmentCovered(from, to, topology.definition.surfaces.map(_.area), topology.grid.toleranceMeters)
  }

  /** This index describes cell centres, not every possible position inside each cell. */
  def precomputeCellCenters(rangeMeters: Double, maxCandidatePairs: Int): Map[SpatialCellId, Vector[SpatialCellId]] = {
    require(rangeMeters.isFinite && rangeMeters >= 0.0 && maxCandidatePairs > 0, "invalid visibility precomputation budget")
    var examined = 0
    topology.cells.keys.toVector.sortBy(id => (id.column, id.row)).map { id =>
      val origin = topology.grid.center(id)
      val nearby = topology.cellsWithin(Bounds2(origin.x - rangeMeters, origin.y - rangeMeters,
        origin.x + rangeMeters, origin.y + rangeMeters))
      val visibleIds = nearby.filter { cell =>
        require(examined < maxCandidatePairs, "visibility precomputation exceeds pair budget")
        examined += 1
        visible(origin, topology.grid.center(cell.id), rangeMeters)
      }.map(_.id).toVector.sortBy(cell => (cell.column, cell.row))
      id -> visibleIds
    }.toMap
  }
}
