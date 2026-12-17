package org.interscity.htc
package model.hybrid.entity.event.data.subway

import core.entity.event.data.BaseEventData

import org.apache.pekko.actor.ActorRef

case class SubwayRequestUnloadPassengerData(
  nodeId: Long,
  nodeRef: ActorRef,
  vehicleDistance: Double = 0.0,
  alightingAllowed: Boolean = true,
  stationId: Option[Long] = None,
  stationRevision: Long = 0L
) extends BaseEventData
