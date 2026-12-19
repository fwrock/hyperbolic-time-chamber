package org.interscity.htc
package model.mobility.entity.state

import core.entity.state.{ BaseState, SpatialPosition, SpatialState }

import org.htc.protobuf.core.entity.actor.Identify

import scala.collection.mutable

case class BusStopState(
  nodeId: Long,
  label: String,
  people: mutable.Map[String, mutable.Seq[Identify]] = mutable.Map.empty,
  deadLines: mutable.Set[String] = mutable.Set.empty
) extends BaseState(scheduleOnTimeManager = false) with SpatialState {

  override def initialSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    nodePosition(nodeId)
}
