package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData

final case class RailStationVisitResponse(requestId: Long, requestSeq: Long, alightingAllowed: Boolean,
  stationId: Long, revision: Long) extends BaseEventData
