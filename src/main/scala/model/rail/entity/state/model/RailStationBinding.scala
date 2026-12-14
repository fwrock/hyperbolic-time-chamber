package org.interscity.htc.model.rail.entity.state.model

final case class RailStationBinding(stationManagerId: Long, services: List[RailStationService]) {
  require(services.nonEmpty, "rail station binding needs services")
  require(services.map(_.service).distinct.size == services.size, "duplicate rail station service")
  require(services.exists(_.operatorId == stationManagerId), "station manager must operate a line serving the station")

  def interned: RailStationBinding = copy(services = services.map(s => s.copy(service = s.service.interned)))
}
