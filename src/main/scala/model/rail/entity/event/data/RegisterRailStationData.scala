package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.rail.entity.state.model.RailStationAssignment

final case class RegisterRailStationData(assignment: RailStationAssignment) extends BaseEventData
