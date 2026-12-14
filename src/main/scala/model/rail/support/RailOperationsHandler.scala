package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.entity.event.data.*
import org.interscity.htc.model.rail.entity.event.enumeration.RailEventType

final class RailOperationsHandler(stateFn: () => RailServiceManagerState, setStateFn: RailServiceManagerState => Unit,
  stationSendFn: (Long, AnyRef, RailEventType) => Unit, vehicleSendFn: (Long, AnyRef, RailEventType) => Unit) {
  def publishSchedules(): Unit = {
    stateFn().registeredStations.values.toList.sortBy(_.stationId).foreach { assignment =>
      val s = stateFn()
      val id = assignment.stationId.toString
      val changes = s.serviceChanges.filter(_.stationId == assignment.stationId)
      val holds = s.technicalHolds.filter(h => assignment.dispatchServices.contains(h.service))
      if ((changes.nonEmpty || holds.nonEmpty) && !s.sentDispatchSchedules(id)) {
        setStateFn(s.copy(sentDispatchSchedules = s.sentDispatchSchedules + id))
        stationSendFn(assignment.stationId, SetRailDispatchSchedule(RailDispatchSchedule(s.operationRevision, changes, holds)),
          RailEventType.SetRailDispatchSchedule)
      }
      val current = stateFn()
      val closures = current.stationClosures.filter(_.stationId == assignment.stationId)
      if (closures.nonEmpty && !current.sentStationSchedules(id)) {
        setStateFn(current.copy(sentStationSchedules = current.sentStationSchedules + id))
        stationSendFn(assignment.stationId, SetRailStationSchedule(RailStationSchedule(current.operationRevision, closures)),
          RailEventType.SetRailStationSchedule)
      }
    }
  }

  def registerVehicle(id: Long, service: RailServiceKey, authorized: Boolean): Boolean = {
    val s = stateFn()
    if (!authorized || !s.stations.exists(_.services.contains(service)) ||
        s.registeredVehicles.get(id.toString).exists(_ != service)) false
    else {
      setStateFn(s.copy(registeredVehicles = s.registeredVehicles.updated(id.toString, service.interned)))
      val holds = s.technicalHolds.filter(_.applies(id, service))
      if (holds.nonEmpty && !s.sentVehicleSchedules(id.toString)) {
        setStateFn(stateFn().copy(sentVehicleSchedules = stateFn().sentVehicleSchedules + id.toString))
        vehicleSendFn(id, SetRailTechnicalSchedule(RailTechnicalSchedule(s.operationRevision, holds)), RailEventType.SetRailTechnicalSchedule)
      }
      true
    }
  }
}
