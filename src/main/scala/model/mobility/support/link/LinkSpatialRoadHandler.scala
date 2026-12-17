package org.interscity.htc.model.mobility.support.link

import org.interscity.htc.core.util.str.{StringPool, StringUtil}
import org.interscity.htc.model.mobility.entity.state.LinkState
import org.interscity.htc.model.mobility.entity.event.data.EnterLinkData
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.walking.*
import org.interscity.htc.model.disruption.RoadDisruption

final class LinkSpatialRoadHandler(
  stateFn: () => LinkState, setStateFn: LinkState => Unit, linkIdFn: () => Long,
  tickFn: () => Long, topologyFn: SpatialLinkConfig => SpatialTopology
) {
  def validate(): Unit = stateFn().spatial.filter(_.config.road.nonEmpty).foreach { spatial =>
    val state = stateFn()
    val topology = topologyFn(spatial.config)
    SpatialRoadOccupancy.validate(topology, SpatialDomainRef(SpatialDomainKind.Link, linkIdFn()),
      spatial.config.road.get, state.length)
    require(state.vehiclesByLane.valuesIterator.flatten.forall(_.minGap >= topology.grid.cellSizeMeters),
      "shared MICRO requires a minimum vehicle gap at least as large as a spatial cell")
    syncVehicles()
  }

  def syncVehicles(): Unit = stateFn().spatial.filter(_.config.road.nonEmpty).foreach { spatial =>
    val state = stateFn()
    val road = spatial.config.road.get
    val placements = if (state.isMicroMode) state.vehiclesByLane.toVector.sortBy(_._1).flatMap { case (_, lane) =>
      lane.toVector.flatMap { v =>
        SpatialRoadOccupancy.footprint(road, state.length, v.position, v.vehicleLength).map(f =>
          SpatialPlacement(SpatialEntityRef(StringPool.intern(StringUtil.getModelClassName(v.shardId)), v.actorId), f))
      }
    } else if (state.registered.size > 0) Vector(SpatialPlacement(
      SpatialEntityRef("spatial.meso-road", linkIdFn()),
      SpatialRoadOccupancy.footprint(road, state.length, state.length, state.length).get))
    else Vector.empty
    setStateFn(state.copy(spatial = Some(spatial.copy(vehicleOccupancy = placements))))
  }

  def entryAllowed(data: EnterLinkData, lane: Int): Boolean = stateFn().spatial.filter(_.config.road.nonEmpty).forall { spatial =>
    val state = stateFn()
    val topology = topologyFn(spatial.config)
    require(lane == 0 && !data.mesoOriginAtEnd, "shared spatial roads require full-link single-lane entry")
    require(!state.isMicroMode || data.minGap.getOrElse(2.0) >= topology.grid.cellSizeMeters,
      "shared MICRO requires a minimum vehicle gap at least as large as a spatial cell")
    SpatialRoadOccupancy.entryAllowed(spatial, topology, state.length, data.initialPosition, data.actorSize,
      state.isMesoMode, tickFn())
  }

  def restrictions(tick: Long): List[RoadDisruption] = stateFn().spatial.filter(_.config.road.nonEmpty).toList.flatMap { spatial =>
    SpatialRoadOccupancy.barriers(spatial, topologyFn(spatial.config), stateFn().length, tick).zipWithIndex.map { case (b, i) =>
      RoadDisruption(s"spatial-road-$i", math.max(0L, tick - 1), Math.addExact(tick, 1),
        blockPassage = true, fromPositionMeters = b.fromMeters, toPositionMeters = Some(b.toMeters))
    }
  }
}
