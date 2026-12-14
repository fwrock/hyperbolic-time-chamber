package org.interscity.htc.model.rail.entity.state.model

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class RailDispatchState(schedules: Map[String, RailDispatchSchedule] = Map.empty,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) lastDepartures: Map[String, Long] = Map.empty,
  observations: Map[String, RailDispatchObservation] = Map.empty, noticeRevision: Long = 0L,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) pendingBirths: Set[Long] = Set.empty)
