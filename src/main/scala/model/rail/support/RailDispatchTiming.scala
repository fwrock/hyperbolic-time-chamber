package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.state.model.*

object RailDispatchTiming {
  def conditions(dispatch: RailDispatchState, service: RailServiceKey, baseInterval: Long, tick: Long): RailServiceConditions = {
    val active = dispatch.schedules.valuesIterator.flatMap(_.changes).filter(c => c.service == service && c.active(tick)).toList
    RailServiceConditions(active.flatMap(_.headwayTicks).maxOption.getOrElse(baseInterval),
      active.flatMap(_.capacity).minOption, active.flatMap(_.numberOfPorts).minOption)
  }
  def nextBoundary(dispatch: RailDispatchState, tick: Long): Option[Long] =
    dispatch.schedules.valuesIterator.flatMap(_.changes).flatMap(c => Iterator(c.beginTick, c.endTick)).filter(_ > tick).minOption

  def departureTick(dispatch: RailDispatchState, service: RailServiceKey, firstTick: Long, interval: Long, now: Long): Long =
    dispatch.lastDepartures.get(service.key).map { last =>
      val due = if (interval <= Long.MaxValue - last) last + interval else Long.MaxValue
      math.max(now, due)
    }.getOrElse(math.max(now, firstTick))
}
