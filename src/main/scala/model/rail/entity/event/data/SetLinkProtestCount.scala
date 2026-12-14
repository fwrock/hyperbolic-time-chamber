package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData

final case class SetLinkProtestCount(revision: Long, count: Int) extends BaseEventData {
  require(revision > 0 && count >= 0, "invalid link protest update")
}
