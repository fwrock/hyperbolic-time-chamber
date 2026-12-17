package org.interscity.htc
package model.mobility.entity.state.model

import core.types.Tick
import com.fasterxml.jackson.databind.annotation.JsonDeserialize

case class SubwayLineInformation(
  interval: Tick,
  var nextTick: Tick = -1,
  @JsonDeserialize(contentAs = classOf[java.lang.Long])
  firstDepartureTick: Option[Tick] = None
) {
  require(interval > 0 && firstDepartureTick.forall(_ >= 0), "invalid rail departure baseline")
}
