package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.event.enumeration.RailCommandStatus

object RailScheduleValidation {
  def status[A](authorized: Boolean, old: Option[(Long, A)], revision: Long, value: A): RailCommandStatus = {
    import RailCommandStatus.*
    if (!authorized) Unauthorized
    else old match {
      case Some((r, _)) if revision < r => Obsolete
      case Some((r, v)) if revision == r => if (v == value) AlreadyApplied else Conflict
      case _ => Applied
    }
  }
}
