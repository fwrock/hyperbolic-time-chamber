package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.rail.entity.state.model.RailTechnicalSchedule

final case class SetRailTechnicalSchedule(schedule: RailTechnicalSchedule) extends BaseEventData {
  require(schedule.revision > 0, "rail schedule command needs a positive revision")
}
