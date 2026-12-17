package org.interscity.htc.model.rail.entity.configuration

import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause

final case class RailStationClosure(id: String, stationId: Long, beginTick: Long, endTick: Long,
  cause: RailRestrictionCause = RailRestrictionCause.Maintenance) {
  require(id != null && id.nonEmpty && beginTick >= 0 && endTick > beginTick, "invalid planned rail station closure")
  def active(tick: Long): Boolean = beginTick <= tick && tick < endTick
}
