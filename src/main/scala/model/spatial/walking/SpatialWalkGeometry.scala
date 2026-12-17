package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*

object SpatialWalkGeometry {
  def valid(topology: SpatialTopology, begin: BeginSpatialWalk, entity: SpatialEntityRef): Boolean = {
    val sections = begin.route.sections
    val interiors = sections.forall { section =>
      if (!topology.cells.valuesIterator.exists(_.owner == section.domain)) false
      else {
        val kernel = new SpatialOccupancy(topology, Some(section.domain))
        kernel.add(SpatialSnapshot(), SpatialPlacement(entity, PedestrianFootprint(Pose2(section.points.head)))).isRight &&
        section.points.sliding(2).filter(_.size == 2).forall { pair =>
          val placement = SpatialPlacement(entity, PedestrianFootprint(Pose2(pair.head)))
          kernel.add(SpatialSnapshot(), placement).toOption.exists { state =>
            kernel.resolve(state, Vector(SpatialMotionIntent(entity, 0, Pose2(pair.last))), 1).accepted.nonEmpty
          }
        }
      }
    }
    interiors && sections.sliding(2).filter(_.size == 2).forall(pair => bridge(topology, pair.head, pair.last,
      begin.route.speedMetersPerSecond))
  }

  /** Both boundary cells remain occupied/reserved throughout this one-second crossing. */
  def bridge(topology: SpatialTopology, source: SpatialWalkSection, target: SpatialWalkSection, speed: Double): Boolean = {
    val from = source.points.last
    val to = target.points.head
    val cells = for {
      a <- topology.cellAt(from).filter(_.owner == source.domain)
      b <- topology.cellAt(to).filter(_.owner == target.domain)
    } yield (a, b)
    cells.exists { case (a, b) =>
      val adjacent = (BigInt(a.id.column) - BigInt(b.id.column)).abs +
        (BigInt(a.id.row) - BigInt(b.id.row)).abs == 1
      val bounds = Bounds2(math.min(from.x, to.x), math.min(from.y, to.y), math.max(from.x, to.x), math.max(from.y, to.y))
      adjacent && from.distance(to) <= speed && topology.grid.candidates(bounds, inclusiveMax = true, limit = 9).exists { ids =>
        ids.filter(id => topology.grid.area(id).segmentInterval(from, to).nonEmpty)
          .forall(id => id == a.id || id == b.id)
      }
    }
  }
}
