package org.interscity.htc.model.rail.entity.configuration

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey
import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause

final case class RailTechnicalHold(id: String, service: RailServiceKey, beginTick: Long, endTick: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) vehicleId: Option[Long] = None,
  cause: RailRestrictionCause = RailRestrictionCause.TechnicalFailure) {
  require(id != null && id.nonEmpty && beginTick >= 0 && endTick > beginTick, "invalid rail technical hold")
  def active(tick: Long): Boolean = beginTick <= tick && tick < endTick
  def applies(id: Long, key: RailServiceKey): Boolean = service == key && vehicleId.forall(_ == id)
}
