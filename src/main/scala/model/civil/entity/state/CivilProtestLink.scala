package org.interscity.htc.model.civil.entity.state

import com.fasterxml.jackson.databind.annotation.JsonDeserialize

final case class CivilProtestLink(linkId: Long,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) nodeIds: List[Long]) {
  require(nodeIds.nonEmpty && nodeIds.distinct.size == nodeIds.size, "protest link needs distinct presence nodes")
}
