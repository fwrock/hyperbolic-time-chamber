package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.CivilSpatialConfig
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2
import org.interscity.htc.model.spatial.walking.*
import scala.collection.mutable

/** Refines the native graph route into a bounded four-neighbour path, without reading dynamic occupancy. */
object CivilSpatialWalking {
  def route(topology: SpatialTopology, config: CivilSpatialConfig, origin: Long, destination: Long,
    nativeRoute: Vector[(Long, Long)], start: Option[Point2], hold: Boolean, anchorKey: Long = 0L): Option[SpatialWalkRoute] = {
    require(config.speedMetersPerSecond >= topology.grid.cellSizeMeters,
      "civil spatial walking requires a speed sufficient to bridge adjacent cells in one tick")
    if (origin != destination && (nativeRoute.isEmpty || nativeRoute.last._2 != destination)) return None
    val domains = Vector(SpatialDomainRef(SpatialDomainKind.Node, origin)) ++ nativeRoute.flatMap { case (link, node) =>
      Vector(SpatialDomainRef(SpatialDomainKind.Link, config.physicalLink(link)), SpatialDomainRef(SpatialDomainKind.Node, node))
    }
    if (domains.size > 63) return None
    def anchor(domain: SpatialDomainRef): Option[SpatialCellId] = topology.cellsByDomain.get(domain).filter(_.nonEmpty)
      .map(cells => cells(Math.floorMod(anchorKey, cells.size.toLong).toInt))
    val source = start match {
      case Some(point) => topology.cellAt(point).filter(_.owner == domains.head).map(_.id)
      case None => anchor(domains.head)
    }
    val target = if (hold && config.destinationPoint.nonEmpty)
      config.destinationPoint.flatMap(topology.cellAt).filter(_.owner == domains.last).map(_.id)
    else if (origin == destination) source else anchor(domains.last)
    if (source.isEmpty || target.isEmpty) return None
    type Step = (Int, SpatialCellId)
    val first: Step = (0, source.get)
    val last: Step = (domains.size - 1, target.get)
    val queue = mutable.Queue(first)
    val previous = mutable.Map.empty[Step, Step]
    val seen = mutable.Set(first)
    while (queue.nonEmpty && !seen(last) && seen.size < config.maxSearchCells) {
      val current = queue.dequeue()
      val (index, cell) = current
      val neighbors = Vector((-1L, 0L), (0L, -1L), (0L, 1L), (1L, 0L)).flatMap { case (dx, dy) =>
        for {
          x <- scala.util.Try(Math.addExact(cell.column, dx)).toOption
          y <- scala.util.Try(Math.addExact(cell.row, dy)).toOption
          next <- topology.cells.get(SpatialCellId(x, y))
          nextIndex <- if (next.owner == domains(index)) Some(index)
            else Option.when(domains.lift(index + 1).contains(next.owner))(index + 1)
        } yield (nextIndex, next.id)
      }
      neighbors.foreach { next =>
        if (!seen(next) && seen.size < config.maxSearchCells) {
          seen += next
          previous(next) = current
          queue.enqueue(next)
        }
      }
    }
    if (!seen(last)) return None
    var steps = Vector(last)
    while (steps.head != first) steps = previous(steps.head) +: steps
    val sections = domains.indices.map { index =>
      val cells = steps.filter(_._1 == index).map(_._2)
      val turns = cells.indices.filter { i =>
        i == 0 || i == cells.size - 1 ||
          (cells(i).column - cells(i - 1).column, cells(i).row - cells(i - 1).row) !=
            (cells(i + 1).column - cells(i).column, cells(i + 1).row - cells(i).row)
      }.map(i => topology.grid.center(cells(i))).toVector
      SpatialWalkSection(domains(index), turns)
    }.toVector
    val initial = start.filter(_ != sections.head.points.head).fold(sections.head)(p =>
      sections.head.copy(points = p +: sections.head.points))
    val normalized = initial +: sections.tail
    if (normalized.map(_.points.size).sum > 256) return None
    val route = SpatialWalkRoute(nativeRoute.headOption.map(_._1).getOrElse(0L), normalized.head.points,
      config.speedMetersPerSecond, normalized.tail, originDomain = Some(domains.head), holdAtDestination = hold)
    Option.when(SpatialWalkGeometry.valid(topology, BeginSpatialWalk(1, origin, destination, route),
      SpatialEntityRef("civil.routing", 0)))(route)
  }
}
