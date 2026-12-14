package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailScenarioConfiguration(
  lines: List[RailLineDefinition],
  dispatchPoints: List[RailDispatchPoint] = Nil,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) stationManagerOverrides: Map[String, Long] = Map.empty,
  startTick: Long = 0L,
  evaluationIntervalTicks: Long = 60L,
  protestPolicies: List[RailStationProtestPolicy] = Nil,
  roadLinks: List[RailRoadLink] = Nil,
  roadNetworkFile: Option[String] = None,
  serviceChanges: List[RailServiceChange] = Nil,
  technicalHolds: List[RailTechnicalHold] = Nil,
  stationClosures: List[RailStationClosure] = Nil
)
