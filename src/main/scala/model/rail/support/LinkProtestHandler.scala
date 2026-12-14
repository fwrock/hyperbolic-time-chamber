package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.event.data.SetLinkProtestCount
import org.interscity.htc.model.rail.entity.state.model.LinkProtestState

object LinkProtestHandler {
  def update(state: Option[LinkProtestState], sourceId: Long, authorizedClass: Boolean,
    data: SetLinkProtestCount, tick: Long): Option[LinkProtestState] = state.map { old =>
    if (authorizedClass && old.environmentId == sourceId && data.revision > old.revision)
      old.copy(count = data.count, revision = data.revision, observedTick = tick)
    else old
  }
}
