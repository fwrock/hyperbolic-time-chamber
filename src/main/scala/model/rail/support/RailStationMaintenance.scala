package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.state.model.{RailStationControl, RailStationSchedule}

object RailStationMaintenance {
  def evaluate(control: RailStationControl, schedule: RailStationSchedule, tick: Long): RailStationControl = {
    val closed = schedule.closures.exists(_.active(tick))
    if (control.scheduledClosed == closed) control
    else control.copy(scheduledClosed = closed, revision = Math.addExact(control.revision, 1L))
  }
  def nextBoundary(schedule: RailStationSchedule, tick: Long): Option[Long] =
    schedule.closures.iterator.flatMap(c => Iterator(c.beginTick, c.endTick)).filter(_ > tick).minOption
}
