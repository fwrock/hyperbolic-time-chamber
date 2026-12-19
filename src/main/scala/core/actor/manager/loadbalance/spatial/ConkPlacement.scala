package org.interscity.htc
package core.actor.manager.loadbalance.spatial

import core.actor.manager.loadbalance.allocation.SpatialAssignment
import core.entity.state.SpatialPosition

case class ConkPlacement(plan: ConkPartitioner.Plan, members: Vector[String]) {
  require(members.nonEmpty && members == members.distinct.sorted && plan.loads.size == members.size,
    "CONK partitions must match the ordered cluster cohort")

  private def unlocatedShard(partition: Int): String = s"conk-unlocated-$partition"

  def shardOwners: Map[String, String] =
    plan.leaves.iterator.map(leaf => leaf.shardId -> members(leaf.partition)).toMap ++
      members.indices.map(index => unlocatedShard(index) -> members(index))

  def assignment(id: Long, actorClass: String, position: Option[SpatialPosition]): SpatialAssignment =
    position match {
      case Some(point) =>
        SpatialAssignment(id.toString, plan.leafAt(point.x, point.y).shardId, actorClass, point.x, point.y)
      case None =>
        val index = Math.floorMod(java.lang.Long.hashCode(id), members.size)
        SpatialAssignment(id.toString, unlocatedShard(index), actorClass, 0.0, 0.0, hasPosition = false)
    }
}
