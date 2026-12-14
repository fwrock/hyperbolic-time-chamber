package org.interscity.htc.model.rail.entity.state.model

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailStationService(service: RailServiceKey, operatorId: Long, dispatch: Boolean = false,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) intervalTicks: Option[Long] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) firstDepartureTick: Option[Long] = None) {
  require(intervalTicks.forall(_ > 0) && firstDepartureTick.forall(_ >= 0), "invalid managed rail service baseline")
}
