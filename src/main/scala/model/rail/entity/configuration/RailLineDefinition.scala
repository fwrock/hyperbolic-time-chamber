package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailLineDefinition(
  lineId: String,
  operatorId: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) stationIds: List[Long],
  directions: List[String]
) {
  require(lineId != null && lineId.trim.nonEmpty, "rail line needs an ID")
  require(stationIds.nonEmpty && stationIds.distinct.size == stationIds.size, "rail line needs distinct stations")
  require(directions.nonEmpty && directions.forall(d => d != null && d.trim.nonEmpty) && directions.distinct.size == directions.size,
    "rail line needs distinct directions")
}
