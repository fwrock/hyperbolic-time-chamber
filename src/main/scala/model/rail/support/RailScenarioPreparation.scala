package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.{RailDispatchPoint, RailLineDefinition, RailScenarioPlan, RailStationProtestPolicy, RailRoadLink, RailServiceChange, RailTechnicalHold, RailStationClosure}
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.{RailServiceKey, RailStationBinding, RailStationService}

object RailScenarioPreparation {
  def prepare(
    lines: List[RailLineDefinition],
    dispatchPoints: List[RailDispatchPoint] = Nil,
    stationManagerOverrides: Map[String, Long] = Map.empty,
    startTick: Long = 0L,
    evaluationIntervalTicks: Long = 60L,
    protestPolicies: List[RailStationProtestPolicy] = Nil,
    roadLinks: List[RailRoadLink] = Nil,
    serviceChanges: List[RailServiceChange] = Nil,
    technicalHolds: List[RailTechnicalHold] = Nil,
    stationClosures: List[RailStationClosure] = Nil
  ): RailScenarioPlan = {
    require(lines.nonEmpty && lines.map(_.lineId).distinct.size == lines.size, "rail scenario needs distinct lines")
    require(dispatchPoints.map(p => (p.stationId,p.service)).distinct.size == dispatchPoints.size, "duplicate rail dispatch point")
    val byLine = lines.map(l => l.lineId -> l).toMap
    dispatchPoints.foreach { point =>
      require(byLine.get(point.service.lineId).exists(l => l.stationIds.contains(point.stationId) &&
        l.directions.contains(point.service.direction)), "dispatch point does not belong to its rail service")
    }
    val byStation = lines.flatMap(l => l.stationIds.map(_ -> l)).groupMap(_._1)(_._2)
    require(stationManagerOverrides.forall { case (id, operator) =>
      id.toLongOption.exists(station => byStation.get(station).exists(_.exists(_.operatorId == operator)))
    }, "station manager override must be an operator serving the station")
    val connections = lines.map { line =>
      line.lineId -> line.stationIds.flatMap(byStation).map(_.lineId).filterNot(_ == line.lineId).distinct.size
    }.toMap
    val bindings = byStation.map { case (station, serving) =>
      val winner = serving.sortBy(l => (-l.stationIds.size, -connections(l.lineId), l.lineId)).head
      val manager = stationManagerOverrides.getOrElse(station.toString, winner.operatorId)
      val services = serving.sortBy(_.lineId).flatMap { line => line.directions.sorted.map { direction =>
        val service = RailServiceKey(line.lineId, direction)
        val point = dispatchPoints.find(p => p.stationId == station && p.service == service)
        RailStationService(service, line.operatorId, point.nonEmpty, point.flatMap(_.intervalTicks), point.flatMap(_.firstDepartureTick))
      }}
      station.toString -> RailStationBinding(manager, services)
    }
    val assignments = bindings.toList.sortBy(_._1.toLong).flatMap { case (station, binding) =>
      RailStationRegistration.messages(station.toLong, binding).map { case (operator, message) => operator -> message.assignment }
    }.groupMap(_._1)(_._2)
    require(protestPolicies.map(_.stationId).distinct.size == protestPolicies.size, "duplicate station protest policy")
    val preparedPolicies = protestPolicies.map { policy =>
      require(bindings.contains(policy.stationId.toString), "protest policy references an unknown station")
      val links = RailStationCatchment.links(policy.accessNodeIds, policy.radiusMeters, roadLinks)
      require(links.nonEmpty, "station protest catchment has no road links")
      policy.copy(linkIds = links)
    }
    require(serviceChanges.map(_.id).distinct.size == serviceChanges.size &&
      technicalHolds.map(_.id).distinct.size == technicalHolds.size && stationClosures.map(_.id).distinct.size == stationClosures.size,
      "duplicate rail operation plan ID")
    require(serviceChanges.forall(c => dispatchPoints.exists(p => p.stationId == c.stationId && p.service == c.service)),
      "rail service change requires a declared dispatch point")
    require(technicalHolds.forall(h => byLine.get(h.service.lineId).exists(_.directions.contains(h.service.direction))),
      "rail technical hold references an unknown service")
    require(stationClosures.forall(c => bindings.contains(c.stationId.toString)), "rail station closure references an unknown station")
    val operators = lines.groupBy(_.operatorId).map { case (operator, owned) =>
      operator.toString -> RailServiceManagerState(startTick, evaluationIntervalTicks, owned.map(_.lineId).sorted,
        assignments(operator).sortBy(_.stationId), protestPolicies = preparedPolicies.filter(p =>
          bindings(p.stationId.toString).stationManagerId == operator).sortBy(_.stationId),
        serviceChanges = serviceChanges.filter(c => byLine(c.service.lineId).operatorId == operator),
        technicalHolds = technicalHolds.filter(h => byLine(h.service.lineId).operatorId == operator),
        stationClosures = stationClosures.filter(c => bindings(c.stationId.toString).stationManagerId == operator))
    }
    RailScenarioPlan(bindings, operators)
  }
}
