package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2

object HarSurroundPolicy {
  def observe(config: HarSurroundConfig, seen: SpatialObservation, topology: SpatialTopology): HarSurroundObservation = {
    require(seen.status == SpatialObservationStatus.Complete && topology.cellAt(seen.origin).nonEmpty,
      "HAR surround requires confirmed spatial observation")
    val police = seen.visible.filter(p => CivilActorClasses.isPolice(p.entity.classType))
    val visibility = new SpatialVisibility(topology)
    val directions = Vector(HarCardinal.North -> Point2(0, 1), HarCardinal.East -> Point2(1, 0),
      HarCardinal.South -> Point2(0, -1), HarCardinal.West -> Point2(-1, 0))
    val blocked = directions.flatMap { case (direction, offset) =>
      val end = seen.origin + offset * config.probeDistanceMeters
      if (!visibility.visible(seen.origin, end, config.probeDistanceMeters))
        Some(HarCardinalBlock(direction, HarCardinalObstacle.Wall))
      else {
        val occupants = police.filter(p => topology.grid.area(topology.grid.cellAt(p.footprint.pose.position))
          .segmentInterval(seen.origin, end).exists(span =>
            (span.end - span.begin) * config.probeDistanceMeters > topology.grid.toleranceMeters))
          .map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType))).sortBy(_.key)
        Option.when(occupants.nonEmpty)(HarCardinalBlock(direction, HarCardinalObstacle.Police, occupants))
      }
    }
    HarSurroundObservation(blocked)
  }
}
