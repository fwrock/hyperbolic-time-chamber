package org.interscity.htc.model.rail.entity.event.enumeration

enum RailEventType:
  case RegisterRailStation, SetLinkProtestCount, SetStationRestriction, RailCommandResult, RailStationAccessDenied
  case RailStationVisitRequest, RailStationVisitResponse
  case RegisterRailVehicle, SetRailDispatchSchedule, SetRailStationSchedule, SetRailTechnicalSchedule, RailScheduleResult
