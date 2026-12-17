package org.interscity.htc.model.rail.entity.state.model

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailDispatchObservation(conditions: RailServiceConditions,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) nextDepartureTick: Option[Long])
