package org.interscity.htc.model.rail.entity.state.model

final case class RailServiceRoute(service: RailServiceKey, stops: List[RailRouteStop]) {
  require(stops.nonEmpty, "managed rail route needs stops")
}
