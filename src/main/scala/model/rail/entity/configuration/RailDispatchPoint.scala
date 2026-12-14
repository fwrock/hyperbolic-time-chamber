package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey

final case class RailDispatchPoint(stationId: Long, service: RailServiceKey,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) intervalTicks: Option[Long] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) firstDepartureTick: Option[Long] = None) {
  require(intervalTicks.forall(_ > 0) && firstDepartureTick.forall(_ >= 0), "invalid rail dispatch baseline")
}
