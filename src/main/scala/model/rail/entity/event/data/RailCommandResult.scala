package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.rail.entity.event.enumeration.{RailCommandStatus, RailRestrictionCause}

final case class RailCommandResult(cause: RailRestrictionCause, revision: Long, status: RailCommandStatus,
  closed: Boolean, appliedTick: Long) extends BaseEventData
