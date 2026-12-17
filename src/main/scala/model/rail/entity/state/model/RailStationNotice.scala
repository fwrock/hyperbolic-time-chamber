package org.interscity.htc.model.rail.entity.state.model

final case class RailStationNotice(stationId: Long, accessAllowed: Boolean, alightingAllowed: Boolean, observedTick: Long)
