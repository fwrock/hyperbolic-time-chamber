package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause

final case class SetStationRestriction(cause: RailRestrictionCause, revision: Long, closed: Boolean) extends BaseEventData {
  require(revision > 0, "invalid station restriction command")
}
