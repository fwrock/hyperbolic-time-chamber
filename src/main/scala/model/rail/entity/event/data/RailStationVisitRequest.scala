package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData

final case class RailStationVisitRequest(requestId: Long, line: String) extends BaseEventData
