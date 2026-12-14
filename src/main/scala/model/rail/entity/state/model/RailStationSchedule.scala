package org.interscity.htc.model.rail.entity.state.model

import org.interscity.htc.model.rail.entity.configuration.RailStationClosure

final case class RailStationSchedule(revision: Long = 0L, closures: List[RailStationClosure] = Nil) {
  require(revision >= 0 && closures.map(_.id).distinct.size == closures.size, "invalid rail station schedule")
}
