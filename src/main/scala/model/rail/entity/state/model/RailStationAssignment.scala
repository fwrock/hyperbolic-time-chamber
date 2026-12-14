package org.interscity.htc.model.rail.entity.state.model

final case class RailStationAssignment(
  stationId: Long,
  managesStation: Boolean,
  services: List[RailServiceKey] = Nil,
  dispatchServices: List[RailServiceKey] = Nil
) {
  require(managesStation || services.nonEmpty, "rail assignment needs a management or service role")
  require(services.distinct.size == services.size, "duplicate assigned rail service")
  require(dispatchServices.distinct.size == dispatchServices.size && dispatchServices.forall(services.contains),
    "rail dispatch services must be a distinct subset of assigned services")

  def interned: RailStationAssignment = copy(services = services.map(_.interned), dispatchServices = dispatchServices.map(_.interned))
}
