package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.RailTechnicalHold
import org.interscity.htc.model.rail.entity.state.model.RailVehicleMotion

object RailTechnicalTiming {
  def held(holds: List[RailTechnicalHold], tick: Long): Boolean = holds.exists(_.active(tick))
  def nextBoundary(holds: List[RailTechnicalHold], tick: Long): Option[Long] =
    holds.iterator.flatMap(h => Iterator(h.beginTick, h.endTick)).filter(_ > tick).minOption

  def advance(motion: RailVehicleMotion, holds: List[RailTechnicalHold], tick: Long): RailVehicleMotion = {
    require(tick >= motion.updatedTick, "rail progress evaluated before its latest update")
    val cuts = (List(motion.updatedTick, tick) ++ holds.flatMap(h => List(h.beginTick, h.endTick))
      .filter(t => motion.updatedTick < t && t < tick)).distinct.sorted
    val elapsed = cuts.sliding(2).collect { case List(a, b) if !held(holds, a) => (b - a).toDouble }.sum
    RailVehicleMotion(math.max(0.0, motion.remainingTicks - elapsed), tick)
  }

  def nextWake(motion: RailVehicleMotion, holds: List[RailTechnicalHold], tick: Long): Option[Long] = {
    val boundary = nextBoundary(holds, tick)
    if (held(holds, tick)) boundary
    else {
      val duration = math.max(1L, math.ceil(motion.remainingTicks).toLong)
      val completion = if (duration <= Long.MaxValue - tick) Some(tick + duration) else None
      (completion ++ boundary).minOption
    }
  }
}
