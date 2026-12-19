package org.interscity.htc

package model.mobility.entity.state

import org.interscity.htc.model.rail.entity.state.model.RailDispatchState
import org.interscity.htc.model.rail.entity.state.model.RailServiceRoute
import org.interscity.htc.model.rail.entity.state.model.RailStationSchedule

import org.interscity.htc.model.rail.entity.state.model.RailStationControl

import core.types.Tick

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.entity.state.{ BaseState, SpatialPosition, SpatialState }
import org.interscity.htc.model.mobility.entity.state.enumeration.SubwayStationStateEnum
import org.interscity.htc.model.mobility.entity.state.enumeration.SubwayStationStateEnum.Start
import org.interscity.htc.model.mobility.entity.state.model.{ SubwayInformation, SubwayLineInformation, SubwayRouteEntry }

import org.interscity.htc.model.rail.entity.state.model.RailStationBinding

import scala.collection.mutable

case class SubwayStationState(
  startTick: Tick,
  name: String,
  nodeId: Long,
  terminal: Boolean,
  garage: Boolean,
  lines: mutable.Map[String, SubwayLineInformation],
  subways: mutable.Map[String, mutable.Queue[SubwayInformation]],
  linesRoute: mutable.Map[String, mutable.Queue[SubwayRouteEntry]],
  people: mutable.Map[String, mutable.Seq[Identify]] = mutable.Map.empty,
  var status: SubwayStationStateEnum = Start,
  railBinding: Option[RailStationBinding] = None,
  railControl: RailStationControl = RailStationControl(),
  railDispatch: RailDispatchState = RailDispatchState(),
  railStationSchedule: RailStationSchedule = RailStationSchedule(),
  railRoutes: List[RailServiceRoute] = Nil
) extends BaseState(startTick = startTick) with SpatialState {

  override def initialSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    nodePosition(nodeId)

  require(railBinding.forall(b => b.services.map(_.service.lineId).toSet == lines.keySet.toSet),
    "rail binding must cover exactly the station lines")
  require(railRoutes.map(_.service).distinct.size == railRoutes.size, "duplicate managed rail route")
  railBinding.foreach { binding =>
    val dispatch = binding.services.filter(_.dispatch).map(_.service)
    require(railRoutes.forall(r => dispatch.contains(r.service)), "managed rail route must belong to a dispatched service")
    dispatch.groupBy(_.lineId).foreach { case (line, services) =>
      require(services.size == 1 || services.forall(key => railRoutes.exists(_.service == key)),
        "dispatching both directions requires explicit routes")
      require(subways.get(line).forall(_.forall(v => v.line == line &&
        (services.exists(_.direction == v.direction) || (v.direction.isEmpty && services.size == 1)))),
        "managed departure inventory needs an unambiguous service direction")
    }
  }
  require(railBinding.forall(b => garage || !b.services.exists(_.dispatch)),
    "rail dispatch services require a garage station")
}
