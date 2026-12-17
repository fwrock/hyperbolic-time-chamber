package org.interscity.htc.model.rail.entity.configuration

final case class RailRoadLink(id: Long, from: Long, to: Long, lengthMeters: Double, pedestrianAccess: Boolean = true) {
  require(lengthMeters.isFinite && lengthMeters > 0, "invalid rail catchment road length")
}
