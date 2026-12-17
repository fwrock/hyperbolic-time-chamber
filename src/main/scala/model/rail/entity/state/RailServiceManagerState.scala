package org.interscity.htc.model.rail.entity.state

import org.interscity.htc.model.rail.entity.configuration.RailServiceChange
import org.interscity.htc.model.rail.entity.configuration.RailStationClosure
import org.interscity.htc.model.rail.entity.configuration.RailTechnicalHold
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey

import org.interscity.htc.model.rail.entity.configuration.RailStationProtestPolicy
import org.interscity.htc.model.rail.entity.state.model.RailProtestDecision

import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.str.StringPool
import org.interscity.htc.model.rail.entity.state.model.RailStationAssignment

final case class RailServiceManagerState(
  startTick: Tick = 0L,
  evaluationIntervalTicks: Tick = 60L,
  lines: List[String],
  stations: List[RailStationAssignment],
  registeredStations: Map[String, RailStationAssignment] = Map.empty,
  evaluationCount: Long = 0L,
  lastEvaluationTick: Option[Tick] = None,
  nextEvaluationTick: Option[Tick] = None,
  protestPolicies: List[RailStationProtestPolicy] = Nil,
  protestDecisions: Map[String, RailProtestDecision] = Map.empty,
  serviceChanges: List[RailServiceChange] = Nil,
  technicalHolds: List[RailTechnicalHold] = Nil,
  stationClosures: List[RailStationClosure] = Nil,
  operationRevision: Long = 1L,
  sentDispatchSchedules: Set[String] = Set.empty,
  sentStationSchedules: Set[String] = Set.empty,
  registeredVehicles: Map[String, RailServiceKey] = Map.empty,
  sentVehicleSchedules: Set[String] = Set.empty
) extends BaseState(startTick = startTick) {
  require(startTick >= 0 && evaluationIntervalTicks > 0, "invalid rail manager evaluation schedule")
  require(lines.nonEmpty && lines.forall(s => s != null && s.trim.nonEmpty) && lines.distinct.size == lines.size,
    "rail manager needs distinct line IDs")
  require(stations.nonEmpty && stations.map(_.stationId).distinct.size == stations.size,
    "rail manager needs distinct station assignments")
  require(stations.flatMap(_.services).forall(s => lines.contains(s.lineId)), "assigned service belongs to another operator")
  require(registeredStations.forall { case (id, assignment) =>
    id == assignment.stationId.toString && stations.contains(assignment)
  }, "registered station does not match the scenario assignment")
  require(evaluationCount >= 0 && lastEvaluationTick.forall(_ >= startTick) && nextEvaluationTick.forall(_ >= startTick),
    "invalid rail manager evaluation state")

  require(protestPolicies.map(_.stationId).distinct.size == protestPolicies.size &&
    protestPolicies.forall(p => p.linkIds.nonEmpty && stations.exists(a => a.stationId == p.stationId && a.managesStation)),
    "protest policies must target distinct managed stations")

  require(operationRevision > 0 && serviceChanges.map(_.id).distinct.size == serviceChanges.size &&
    technicalHolds.map(_.id).distinct.size == technicalHolds.size && stationClosures.map(_.id).distinct.size == stationClosures.size,
    "invalid rail operation revision or duplicate plan IDs")
  require(serviceChanges.forall(c => stations.exists(a => a.stationId == c.stationId && a.dispatchServices.contains(c.service))),
    "service change must target an owned dispatch service")
  require(technicalHolds.forall(h => stations.exists(_.services.contains(h.service))), "technical hold must target an owned service")
  require(stationClosures.forall(c => stations.exists(a => a.stationId == c.stationId && a.managesStation)),
    "station maintenance must target a managed station")

  def registrationComplete: Boolean = registeredStations.size == stations.size

  def interned: RailServiceManagerState = copy(lines = lines.map(StringPool.intern),
    serviceChanges = serviceChanges.map(c => c.copy(id = StringPool.intern(c.id), service = c.service.interned)),
    technicalHolds = technicalHolds.map(h => h.copy(id = StringPool.intern(h.id), service = h.service.interned)),
    stationClosures = stationClosures.map(c => c.copy(id = StringPool.intern(c.id))),
    registeredVehicles = registeredVehicles.map { case (id, service) => StringPool.intern(id) -> service.interned },
    stations = stations.map(_.interned), registeredStations = registeredStations.map { case (id, assignment) =>
      StringPool.intern(id) -> assignment.interned
    })
}
