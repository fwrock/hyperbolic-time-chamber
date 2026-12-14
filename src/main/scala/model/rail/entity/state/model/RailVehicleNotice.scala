package org.interscity.htc.model.rail.entity.state.model

final case class RailVehicleNotice(vehicleId: Long, service: RailServiceKey, held: Boolean, observedTick: Long)
