package org.interscity.htc
package model.mobility.micro.strategy

import org.interscity.htc.model.disruption.MicroDisruptionView
import model.mobility.entity.state.model.{VehicleInLane, LaneChangingConfig, LaneChangingModel, LaneConnectionIndex}
import model.mobility.micro.model.KraussModel
import scala.collection.mutable

object DisruptionLaneChanges {
  val BlockerId: Long = -2L
  def obstacle(view: MicroDisruptionView, lane: Int, vehicle: VehicleInLane): Option[VehicleInLane] =
    view.knownBarrier(lane, vehicle.position, vehicle.rearPosition)
      .map(at => VehicleInLane(BlockerId, "", at, 0, 0, 0, maxAcceleration = 0, maxDeceleration = 0))

  def execute(lanes: mutable.Map[Int, mutable.Queue[VehicleInLane]], view: MicroDisruptionView,
    config: LaneChangingConfig, restrictions: Map[Int, String], index: LaneConnectionIndex,
    roadSpeed: Double, dt: Double, time: Double, tick: Long,
    downstream: (Long, Int, Long) => Option[VehicleInLane], changed: (Long, Int, Int, String) => Unit): Set[Long] = {
    if (!view.hasObstacles || config.model == LaneChangingModel.Disabled) return Set.empty
    val moved = mutable.Set.empty[Long]
    def permitted(lane: Int): Boolean = !restrictions.get(lane).exists(Set("bus_lane", "bike_lane", "emergency"))
    def safeSpeed(v: VehicleInLane, lead: VehicleInLane): Double =
      KraussModel.deterministic.calculateSafeVelocity(v.velocity, v.desiredSpeed(roadSpeed),
        math.max(0, v.gapTo(lead)), lead.velocity, v.maxAcceleration, v.maxDeceleration,
        math.max(config.minGapMeters, v.minGap), v.reactionTime, dt)
    def safe(lane: Int, v: VehicleInLane): Boolean = {
      val (ahead, behind) = LaneNeighbours.linear(lanes(lane), v)
      val fronts = ahead.toList ++ (if (ahead.isEmpty) downstream(v.nextLinkId, lane, v.actorId).toList else Nil) ++ obstacle(view, lane, v)
      fronts.forall(lead => v.gapTo(lead) >= math.max(config.minGapMeters, v.minGap) &&
        safeSpeed(v, lead) >= v.velocity - v.maxDeceleration * dt) &&
        behind.forall(f => f.gapTo(v) >= math.max(config.minGapMeters, f.minGap) &&
          safeSpeed(f, v) >= f.velocity - math.min(f.maxDeceleration, config.safeDeceleration) * dt)
    }
    val initial = lanes.toVector.sortBy(_._1).flatMap { case (lane, q) => q.map(v => (lane, v)) }.sortBy(_._2.actorId)
    initial.foreach { case (lane, v) =>
      val needs = view.blockedAhead(lane, v.position, v.rearPosition, config.strategicLookaheadMeters)
      if (needs && v.entryTick < tick && v.pendingExitTick.isEmpty &&
        v.lastLaneChangeSeconds.forall(t => time - t + 1e-9 >= config.strategicCooldownSeconds)) {
        val goals = lanes.keysIterator.filter(permitted)
          .filter(l => !view.blockedAhead(l, v.position, v.rearPosition, config.strategicLookaheadMeters)).toVector
        val goal = goals.sortBy(l => (math.abs(l-lane), l)).headOption
        val legal = index.legalSet(v.nextLinkId)
        val roomToReturn = view.active.filter(e => view.blocks(e, lane) && v.rearPosition < view.end(e))
          .forall(e => view.end(e) + v.vehicleLength + v.minGap < view.length)
        val target = Vector(lane-1, lane+1).filter(lanes.contains).filter(permitted)
          .filter(l => goal.exists(g => math.abs(g-l) < math.abs(g-lane)))
          .filter(l => legal.isEmpty || legal(l) || roomToReturn)
          .filter(l => !view.overlapping(l, v.position, v.rearPosition) && safe(l, v))
          .sortBy(l => (goal.map(g => math.abs(g-l)).getOrElse(Int.MaxValue), l)).headOption
        target.foreach { l =>
          lanes(lane).dequeueAll(_.actorId == v.actorId)
          VehicleInLane.insertFrontToBack(lanes(l), v.copy(lastLaneChangeSeconds = Some(time)))
          moved += v.actorId
          changed(v.actorId, lane, l, "disruption_avoidance")
        }
      }
    }
    moved.toSet
  }
}
