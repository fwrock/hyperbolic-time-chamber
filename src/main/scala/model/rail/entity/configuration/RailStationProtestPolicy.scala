package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailStationProtestPolicy(
  stationId: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) accessNodeIds: List[Long],
  radiusMeters: Double,
  threshold: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) linkIds: List[Long] = Nil
) {
  require(accessNodeIds.nonEmpty && accessNodeIds.distinct.size == accessNodeIds.size, "station protest policy needs distinct accesses")
  require(radiusMeters.isFinite && radiusMeters >= 0 && threshold > 0, "invalid station protest threshold or radius")
  require(linkIds.distinct.size == linkIds.size, "duplicate protest catchment link")
}
