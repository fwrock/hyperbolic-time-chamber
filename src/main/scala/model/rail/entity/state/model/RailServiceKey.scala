package org.interscity.htc.model.rail.entity.state.model

import org.interscity.htc.core.util.str.StringPool

final case class RailServiceKey(lineId: String, direction: String) {
  require(lineId != null && lineId.trim.nonEmpty, "rail service needs a line ID")
  require(direction != null && direction.trim.nonEmpty, "rail service needs a direction")

  def key: String = s"${lineId.length}:$lineId:$direction"

  def interned: RailServiceKey = copy(lineId = StringPool.intern(lineId), direction = StringPool.intern(direction))
}
