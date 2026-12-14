package org.interscity.htc.model.rail.entity.state.model

final case class RailStationControl(restrictions: Map[String, RailStationRestriction] = Map.empty, revision: Long = 0L, scheduledClosed: Boolean = false) {
  require(revision >= 0, "invalid station notice revision")
  def accessAllowed: Boolean = !scheduledClosed && !restrictions.values.exists(_.closed)
  def alightingAllowed: Boolean = accessAllowed
}
