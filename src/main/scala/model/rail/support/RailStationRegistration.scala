package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.event.data.RegisterRailStationData
import org.interscity.htc.model.rail.entity.state.model.{RailStationAssignment, RailStationBinding}

object RailStationRegistration {
  def messages(stationId: Long, binding: RailStationBinding): List[(Long, RegisterRailStationData)] = {
    val operators = (binding.services.map(_.operatorId) :+ binding.stationManagerId).distinct.sorted
    operators.map { operatorId =>
      val owned = binding.services.filter(_.operatorId == operatorId)
      val assignment = RailStationAssignment(stationId, binding.stationManagerId == operatorId,
        owned.map(_.service).sortBy(s => (s.lineId, s.direction)),
        owned.filter(_.dispatch).map(_.service).sortBy(s => (s.lineId, s.direction)))
      operatorId -> RegisterRailStationData(assignment)
    }
  }
}
