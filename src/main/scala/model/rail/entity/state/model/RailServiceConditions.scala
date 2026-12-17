package org.interscity.htc.model.rail.entity.state.model

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailServiceConditions(headwayTicks: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) capacity: Option[Int] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) numberOfPorts: Option[Int] = None)
