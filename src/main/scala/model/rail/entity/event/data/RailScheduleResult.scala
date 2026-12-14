package org.interscity.htc.model.rail.entity.event.data

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.rail.entity.event.enumeration.{RailCommandStatus, RailScheduleKind}

final case class RailScheduleResult(kind: RailScheduleKind, revision: Long, status: RailCommandStatus) extends BaseEventData
