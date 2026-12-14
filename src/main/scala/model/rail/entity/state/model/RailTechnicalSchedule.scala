package org.interscity.htc.model.rail.entity.state.model

import org.interscity.htc.model.rail.entity.configuration.RailTechnicalHold

final case class RailTechnicalSchedule(revision: Long = 0L, holds: List[RailTechnicalHold] = Nil) {
  require(revision >= 0 && holds.map(_.id).distinct.size == holds.size, "invalid rail technical schedule")
}
