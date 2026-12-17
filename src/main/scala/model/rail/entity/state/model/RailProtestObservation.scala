package org.interscity.htc.model.rail.entity.state.model

final case class RailProtestObservation(count: Int, observedTick: Long) {
  require(count >= 0 && observedTick >= 0, "invalid protest observation")
}
