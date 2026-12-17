package org.interscity.htc.model.rail.support

import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.rail.entity.event.data.RegisterRailStationData
import org.interscity.htc.model.rail.entity.event.enumeration.RailRegistrationStatus
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.RailStationAssignment

final class RailServiceManagerHandler(
  stateFn: () => RailServiceManagerState,
  setStateFn: RailServiceManagerState => Unit,
  entityIdFn: () => String,
  tickFn: () => Tick,
  reportFn: (Map[String, Any], String) => Unit
) {
  def register(sourceId: Long, authorizedStationSource: Boolean, data: RegisterRailStationData): RailRegistrationStatus = {
    import RailRegistrationStatus.*
    val s = stateFn()
    val expected = s.stations.find(_.stationId == sourceId)
    val status = if (!authorizedStationSource || data.assignment.stationId != sourceId) UnauthorizedSource
      else expected match {
        case None => UnexpectedStation
        case Some(assignment) if !equivalent(assignment, data.assignment) => AssignmentMismatch
        case Some(_) if s.registeredStations.contains(sourceId.toString) => AlreadyRegistered
        case Some(assignment) =>
          setStateFn(s.copy(registeredStations = s.registeredStations.updated(sourceId.toString, assignment.interned)))
          Registered
      }
    reportFn(Map("operator_id" -> entityIdFn(), "station_id" -> sourceId,
      "tick" -> tickFn(), "status" -> status.toString), "rail_station_registration")
    status
  }

  def evaluate(endTick: Tick): Option[Tick] = {
    val s = stateFn()
    val now = tickFn()
    val next = Option.when(now < endTick && s.evaluationIntervalTicks < endTick - now)(now + s.evaluationIntervalTicks)
    if (now < endTick && !s.lastEvaluationTick.contains(now)) {
      setStateFn(s.copy(evaluationCount = Math.addExact(s.evaluationCount, 1L), lastEvaluationTick = Some(now),
        nextEvaluationTick = next))
      reportFn(Map("operator_id" -> entityIdFn(), "tick" -> now, "registration_complete" -> s.registrationComplete,
        "expected_stations" -> s.stations.size, "registered_stations" -> s.registeredStations.size,
        "dispatch_points" -> s.registeredStations.values.count(_.dispatchServices.nonEmpty)), "rail_operator_evaluation")
    } else if (now >= endTick) setStateFn(s.copy(nextEvaluationTick = None))
    next
  }

  private def equivalent(a: RailStationAssignment, b: RailStationAssignment): Boolean =
    a.stationId == b.stationId && a.managesStation == b.managesStation &&
      a.services.toSet == b.services.toSet && a.dispatchServices.toSet == b.dispatchServices.toSet
}
