package org.interscity.htc.model.rail.entity.state.model

final case class LinkProtestState(environmentId: Long, count: Int = 0, revision: Long = 0L, observedTick: Long = 0L) {
  require(count >= 0 && revision >= 0 && observedTick >= 0, "invalid link protest state")
}
