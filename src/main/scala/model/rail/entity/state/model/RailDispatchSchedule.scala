package org.interscity.htc.model.rail.entity.state.model

import org.interscity.htc.model.rail.entity.configuration.{RailServiceChange, RailTechnicalHold}

final case class RailDispatchSchedule(revision: Long, changes: List[RailServiceChange] = Nil, holds: List[RailTechnicalHold] = Nil) {
  require(revision > 0 && changes.map(_.id).distinct.size == changes.size && holds.map(_.id).distinct.size == holds.size,
    "invalid rail dispatch schedule revision or duplicate IDs")
}
