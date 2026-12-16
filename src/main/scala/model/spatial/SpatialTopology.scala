package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import scala.collection.immutable.TreeMap

enum SpatialDomainKind {
  case Link, Node
}

final case class SpatialDomainRef(kind: SpatialDomainKind, id: Long)
final case class SpatialCellId(column: Long, row: Long)

final case class SpatialGrid(origin: Point2, cellSizeMeters: Double, toleranceMeters: Double = 1e-9) {
  require(cellSizeMeters.isFinite && cellSizeMeters > 0.0, "cell size must be positive finite metres")
  require(toleranceMeters.isFinite && toleranceMeters >= 0.0 && toleranceMeters < cellSizeMeters / 1000.0,
    "invalid metric grid tolerance")

  private def integer(value: Double): Long = {
    require(value.isFinite && value >= Long.MinValue.toDouble && value < Long.MaxValue.toDouble,
      "grid index exceeds the supported range")
    value.toLong
  }

  def cellAt(point: Point2): SpatialCellId = SpatialCellId(
    integer(math.floor((point.x - origin.x) / cellSizeMeters)),
    integer(math.floor((point.y - origin.y) / cellSizeMeters)))

  def area(id: SpatialCellId): ConvexArea = {
    val x = origin.x + id.column.toDouble * cellSizeMeters
    val y = origin.y + id.row.toDouble * cellSizeMeters
    ConvexArea.rectangle(x, y, x + cellSizeMeters, y + cellSizeMeters)
  }

  def center(id: SpatialCellId): Point2 = Point2(
    origin.x + (id.column.toDouble + 0.5) * cellSizeMeters,
    origin.y + (id.row.toDouble + 0.5) * cellSizeMeters)

  private[spatial] def candidates(bounds: Bounds2, inclusiveMax: Boolean, limit: Int): Option[Vector[SpatialCellId]] = {
    val first = cellAt(Point2(bounds.minX, bounds.minY))
    val last = if (inclusiveMax) cellAt(Point2(bounds.maxX, bounds.maxY)) else SpatialCellId(
      integer(math.ceil((bounds.maxX - origin.x) / cellSizeMeters)) - 1L,
      integer(math.ceil((bounds.maxY - origin.y) / cellSizeMeters)) - 1L)
    val columns = BigInt(last.column) - BigInt(first.column) + 1
    val rows = BigInt(last.row) - BigInt(first.row) + 1
    if (columns <= 0 || rows <= 0) return Some(Vector.empty)
    if (columns * rows > limit) return None
    val result = Vector.newBuilder[SpatialCellId]
    var colOffset = 0L
    while (colOffset < columns.toLong) {
      var rowOffset = 0L
      while (rowOffset < rows.toLong) {
        result += SpatialCellId(first.column + colOffset, first.row + rowOffset)
        rowOffset += 1
      }
      colOffset += 1
    }
    Some(result.result())
  }
}

final case class SpatialSurface(id: String, owner: SpatialDomainRef, area: ConvexArea) {
  require(id != null && id.nonEmpty, "surface needs a stable identifier")
}

final case class SpatialTopologyDefinition(
  version: Int,
  coordinateSystem: String,
  grid: SpatialGrid,
  surfaces: Vector[SpatialSurface],
  maxCandidateCells: Int = 100000
) {
  require(version == 1, "unsupported spatial topology version")
  require(coordinateSystem != null && coordinateSystem.startsWith("local-metric:") &&
    coordinateSystem.length > "local-metric:".length, "v1 requires an explicit local-metric coordinate system")
  require(surfaces.nonEmpty && surfaces.map(_.id).distinct.size == surfaces.size, "surface identifiers must be unique")
  require(maxCandidateCells > 0, "spatial preparation needs a finite positive cell budget")
}

final case class SpatialCell(id: SpatialCellId, owner: SpatialDomainRef)

/** Prepared read-only resource, deliberately separate from serializable actor state. */
final class SpatialTopology private (
  val definition: SpatialTopologyDefinition,
  val cells: Map[SpatialCellId, SpatialCell],
  val discardedBorderCells: Int
) {
  val grid: SpatialGrid = definition.grid
  val cellsByDomain: Map[SpatialDomainRef, Vector[SpatialCellId]] = cells.values.toVector.groupBy(_.owner)
    .map { case (owner, entries) => owner -> entries.map(_.id).sortBy(c => (c.column, c.row)) }
  val bounds: Bounds2 = Bounds2(definition.surfaces.map(_.area.bounds.minX).min,
    definition.surfaces.map(_.area.bounds.minY).min, definition.surfaces.map(_.area.bounds.maxX).max,
    definition.surfaces.map(_.area.bounds.maxY).max)
  private val columns = TreeMap.from(cells.values.toVector.groupBy(_.id.column).map { case (column, entries) =>
    column -> TreeMap.from(entries.map(cell => cell.id.row -> cell))
  })

  def cellAt(point: Point2): Option[SpatialCell] =
    if (point.x < bounds.minX || point.x > bounds.maxX || point.y < bounds.minY || point.y > bounds.maxY) None
    else cells.get(grid.cellAt(point))

  def cellsWithin(bounds: Bounds2): Iterator[SpatialCell] = {
    val first = grid.cellAt(Point2(bounds.minX, bounds.minY))
    val last = grid.cellAt(Point2(bounds.maxX, bounds.maxY))
    columns.rangeFrom(first.column).rangeTo(last.column).valuesIterator
      .flatMap(_.rangeFrom(first.row).rangeTo(last.row).valuesIterator)
  }
}

object SpatialTopology {
  def prepare(definition: SpatialTopologyDefinition): SpatialTopology = {
    val grid = definition.grid
    val candidates = scala.collection.mutable.Set.empty[SpatialCellId]
    definition.surfaces.foreach { surface =>
      val ids = grid.candidates(surface.area.bounds, inclusiveMax = false, definition.maxCandidateCells)
        .getOrElse(throw new IllegalArgumentException("surface exceeds the spatial cell budget"))
      candidates ++= ids
      require(candidates.size <= definition.maxCandidateCells, "topology exceeds the spatial cell budget")
    }
    val cells = candidates.iterator.flatMap { id =>
      val square = grid.area(id)
      val covering = definition.surfaces.filter(_.area.covers(square, grid.toleranceMeters))
      val nodeOwners = covering.map(_.owner).filter(_.kind == SpatialDomainKind.Node).distinct
      val owners = if (nodeOwners.nonEmpty) nodeOwners else covering.map(_.owner).distinct
      require(owners.size <= 1, s"cell $id has conflicting physical owners")
      owners.headOption.map(owner => id -> SpatialCell(id, owner))
    }.toMap
    require(cells.nonEmpty, "topology has no whole usable cells")
    new SpatialTopology(definition, cells, candidates.size - cells.size)
  }
}
