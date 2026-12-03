package org.interscity.htc.model.disruption

/** Geometry is in meters; time is in simulation ticks, including sub-tick fractions. */
final class MicroDisruptionView(events: List[RoadDisruption], val lanes: Int, val length: Double, time: Double) {
  val active: List[RoadDisruption] = events.filter(e => e.beginTick <= time && time < e.endTick)
  def end(e: RoadDisruption): Double = e.toPositionMeters.getOrElse(length)
  def blocks(e: RoadDisruption, lane: Int): Boolean = e.blockPassage || e.closedLanes.contains(lane)
  def slows(e: RoadDisruption, lane: Int): Boolean = e.speedFactor < 1 && (e.affectedLanes.isEmpty || e.affectedLanes.contains(lane))
  def barrier(lane: Int, front: Double, rear: Double): Option[Double] =
    active.filter(e => blocks(e, lane) && rear < end(e)).map(e => math.max(front, e.fromPositionMeters)).minOption
  def overlapping(lane: Int, front: Double, rear: Double): Boolean =
    active.exists(e => blocks(e, lane) && front >= e.fromPositionMeters && rear < end(e))
  def blockedAhead(lane: Int, front: Double, rear: Double, lookahead: Double): Boolean =
    knownBarrier(lane, front, rear).exists(_ - front <= lookahead)
  def hasObstacles: Boolean = active.exists(e => e.blockPassage || e.closedLanes.nonEmpty)
  def knownBarrier(lane: Int, front: Double, rear: Double): Option[Double] =
    active.filter(e => blocks(e, lane) && rear < end(e) && e.fromPositionMeters - front <= e.visibilityDistanceMeters)
      .map(e => math.max(front, e.fromPositionMeters)).minOption

  def entryAllowed(from: Double, until: Double): Boolean = {
    val cuts = (List(from) ++ active.filter(_.fromPositionMeters <= until).map(e => math.max(from, e.fromPositionMeters))).distinct
    !active.exists(_.closeEntry) && !cuts.filter(_ < until).exists { at =>
      (0 until lanes).forall(l => active.exists(e => blocks(e, l) && e.fromPositionMeters <= at && at < end(e)))
    }
  }

  def entryFactor(from: Double, until: Double): Double =
    (0 until lanes).map(l => active.filter(e => slows(e, l) && e.fromPositionMeters < until && end(e) > from)
      .map(_.speedFactor).minOption.getOrElse(1.0)).maxOption.getOrElse(1.0)

  def speedTarget(lane: Int, front: Double, rear: Double, roadSpeed: Double, deceleration: Double, dt: Double): Double =
    active.filter(e => slows(e, lane) && rear < end(e) && e.fromPositionMeters - front <= e.visibilityDistanceMeters).map { e =>
      val target = roadSpeed * e.speedFactor
      if (front >= e.fromPositionMeters) target
      else {
        val step = deceleration * dt
        math.max(target, -step + math.sqrt(step * step + target * target + 2 * deceleration * (e.fromPositionMeters - front)))
      }
    }.minOption.getOrElse(Double.PositiveInfinity)

  def visible(lane: Int, front: Double, rear: Double): List[RoadDisruption] = active.filter { e =>
    (e.closeEntry || blocks(e, lane) || slows(e, lane)) && rear < end(e) &&
      e.fromPositionMeters - front <= e.visibilityDistanceMeters
  }
}
