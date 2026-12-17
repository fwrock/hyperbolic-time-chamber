package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.event.data.{RailCommandResult, SetStationRestriction}
import org.interscity.htc.model.rail.entity.event.enumeration.RailCommandStatus
import org.interscity.htc.model.rail.entity.state.model.{RailStationControl, RailStationRestriction}

object RailStationControlHandler {
  def applyCommand(state: RailStationControl, command: SetStationRestriction, authorized: Boolean,
    tick: Long): (RailStationControl, RailCommandResult) = {
    import RailCommandStatus.*
    val old = state.restrictions.get(command.cause.toString)
    val status = if (!authorized) Unauthorized
      else old match {
        case Some(value) if command.revision < value.revision => Obsolete
        case Some(value) if command.revision == value.revision => if (value.closed == command.closed) AlreadyApplied else Conflict
        case _ => Applied
      }
    val updated = if (status == Applied) state.copy(revision = Math.addExact(state.revision, 1L),
      restrictions = state.restrictions.updated(command.cause.toString, RailStationRestriction(command.revision, command.closed))) else state
    (updated, RailCommandResult(command.cause, command.revision, status, !updated.accessAllowed, tick))
  }
}
