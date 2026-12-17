package org.interscity.htc.model.civil.entity.state

final case class CivilProtestConfig(links: List[CivilProtestLink], intervalTicks: Long = 30L,
  beginTick: Long = 0L, endTick: Long = Long.MaxValue) {
  require(intervalTicks > 0 && beginTick >= 0 && endTick > beginTick, "invalid protest publication schedule")
  require(links.nonEmpty && links.map(_.linkId).distinct.size == links.size, "protest coupling needs distinct links")
  private val nodes = links.flatMap(_.nodeIds)
  require(nodes.distinct.size == nodes.size, "a protest presence node must belong to exactly one road link")
}
