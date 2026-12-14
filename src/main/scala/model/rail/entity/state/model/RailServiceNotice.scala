package org.interscity.htc.model.rail.entity.state.model

final case class RailServiceNotice(stationId: Long, service: RailServiceKey, conditions: RailServiceConditions, observedTick: Long,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Long]) nextDepartureTick: Option[Long] = None)
