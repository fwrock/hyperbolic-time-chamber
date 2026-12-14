package org.interscity.htc.model.rail.entity.state.model

final case class RailVehicleMotion(remainingTicks: Double, updatedTick: Long) {
  require(remainingTicks.isFinite && remainingTicks >= 0 && updatedTick >= 0, "invalid rail vehicle progress")
}
