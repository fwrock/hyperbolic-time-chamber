package org.interscity.htc.model.spatial.walking

import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Pose2

final case class SpatialHoldMotionBatch(moves: Vector[PendingSpatialWalk], intents: Vector[SpatialMotionIntent],
  replies: Vector[(PendingSpatialWalk, SpatialHoldMoveResult)])

/** Stateless preparation; the domain resolves these intents together with walking traffic. */
object SpatialHoldMotion {
  def prepare(state: SpatialLinkState, due: Vector[PendingSpatialWalk], tick: Long,
    topology: SpatialTopology, domain: SpatialDomainRef): SpatialHoldMotionBatch = {
    var moves = Vector.empty[PendingSpatialWalk]
    var intents = Vector.empty[SpatialMotionIntent]
    var replies = Vector.empty[(PendingSpatialWalk, SpatialHoldMoveResult)]
    var scheduled = Set.empty[SpatialEntityRef]
    val records = state.records.map(r => r.entity -> r).toMap
    val changing = due.filterNot(_.command.isInstanceOf[MoveSpatialHold]).map(_.entity).toSet
    due.filter(_.command.isInstanceOf[MoveSpatialHold]).foreach { pending =>
      val command = pending.command.asInstanceOf[MoveSpatialHold]
      val old = records.get(pending.entity)
      def reject(status: SpatialWalkStatus): Unit =
        replies :+= pending -> SpatialHoldMoveResult(command, status, old.flatMap(_.placement), 0, tick)
      if (tick <= state.snapshot.tick) reject(SpatialWalkStatus.Occupied)
      else if (changing(pending.entity) || old.forall(r => r.generation != command.generation || r.status != SpatialWalkStatus.Holding))
        reject(SpatialWalkStatus.StaleGeneration)
      else if (old.get.lastHoldMove.exists(_.command == command))
        replies :+= pending -> old.get.lastHoldMove.get
      else if (old.get.lastHoldMove.exists(_.command.motionId >= command.motionId)) reject(SpatialWalkStatus.StaleGeneration)
      else if (!topology.cellAt(command.target).exists(_.owner == domain)) reject(SpatialWalkStatus.InvalidRoute)
      else if (scheduled(pending.entity) || old.get.placement.get.revision != command.expectedRevision)
        reject(SpatialWalkStatus.StaleRevision)
      else if (command.maxDistanceMeters > old.get.begin.get.route.speedMetersPerSecond) reject(SpatialWalkStatus.InvalidRoute)
      else {
        val pose = old.get.placement.get.footprint.pose
        val distance = pose.position.distance(command.target)
        val target = if (distance <= command.maxDistanceMeters) command.target
          else pose.position.interpolate(command.target, command.maxDistanceMeters / distance)
        moves :+= pending
        scheduled += pending.entity
        intents :+= SpatialMotionIntent(pending.entity, command.expectedRevision, Pose2(target, pose.headingRadians))
      }
    }
    SpatialHoldMotionBatch(moves, intents, replies)
  }
}
