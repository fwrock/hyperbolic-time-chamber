package org.interscity.htc.model.rail.entity.state.model

final case class RailStationRestriction(revision: Long, closed: Boolean) {
  require(revision > 0, "invalid station restriction revision")
}
