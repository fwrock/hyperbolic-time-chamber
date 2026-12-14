package org.interscity.htc.model.rail.entity.configuration

import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.RailStationBinding

final case class RailScenarioPlan(
  stationBindings: Map[String, RailStationBinding],
  operatorStates: Map[String, RailServiceManagerState]
)
