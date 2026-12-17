package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey
import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause

final case class RailServiceChange(id: String, stationId: Long, service: RailServiceKey,
  beginTick: Long, endTick: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) headwayTicks: Option[Long] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) capacity: Option[Int] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) numberOfPorts: Option[Int] = None,
  cause: RailRestrictionCause = RailRestrictionCause.Maintenance) {
  require(id != null && id.nonEmpty && beginTick >= 0 && endTick > beginTick, "invalid rail service change interval or ID")
  require(headwayTicks.forall(_ > 0) && capacity.forall(_ > 0) && numberOfPorts.forall(_ > 0), "invalid rail service change values")
  require(capacity.isDefined == numberOfPorts.isDefined && (headwayTicks.nonEmpty || capacity.nonEmpty),
    "rail capacity changes need both capacity and doors, or a headway change")
  def active(tick: Long): Boolean = beginTick <= tick && tick < endTick
}
