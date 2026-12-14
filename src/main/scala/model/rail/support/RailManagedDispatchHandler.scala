package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.state.model.*

final class RailManagedDispatchHandler(stateFn: () => RailDispatchState, setStateFn: RailDispatchState => Unit,
  servicesFn: () => List[RailServiceKey], baselineFn: RailServiceKey => (Long, Long),
  hasVehicleFn: RailServiceKey => Boolean, departFn: (RailServiceKey, RailServiceConditions, Long) => Boolean,
  noticeFn: (RailServiceKey, RailServiceConditions, Long, Long) => Unit,
  availabilityFn: (RailServiceKey, Long) => Option[Long] = (_, _) => None) {
  def evaluate(tick: Long, endTick: Long, dispatchNow: Boolean): Option[Long] = {
    if (tick >= endTick) return None
    val wakes = servicesFn().sortBy(s => (s.lineId, s.direction)).flatMap { service =>
      val (interval, first) = baselineFn(service)
      val conditions = RailDispatchTiming.conditions(stateFn(), service, interval, tick)
      val nextDeparture = if (!hasVehicleFn(service)) None
      else {
        val due = RailDispatchTiming.departureTick(stateFn(), service, first, conditions.headwayTicks, tick)
        val available = availabilityFn(service, tick)
        if (due <= tick && available.exists(_ > tick)) available
        else if (dispatchNow && due <= tick) {
          val departed = departFn(service, conditions, tick)
          if (departed) setStateFn(stateFn().copy(lastDepartures = stateFn().lastDepartures.updated(service.key, tick)))
          Option.when(hasVehicleFn(service) && conditions.headwayTicks <= Long.MaxValue - tick)(tick + conditions.headwayTicks)
        } else Some(if (due <= tick) Math.addExact(tick, 1L) else due)
      }
      val observation = RailDispatchObservation(conditions, nextDeparture)
      if (!stateFn().observations.get(service.key).contains(observation)) {
        val next = stateFn().copy(observations = stateFn().observations.updated(service.key, observation),
          noticeRevision = Math.addExact(stateFn().noticeRevision, 1L))
        setStateFn(next)
        noticeFn(service, conditions, next.noticeRevision, tick)
      }
      nextDeparture
    }
    (wakes ++ RailDispatchTiming.nextBoundary(stateFn(), tick)).filter(t => t > tick && t < endTick).minOption
  }
}
