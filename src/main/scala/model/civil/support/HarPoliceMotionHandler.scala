package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.walking.*
import org.interscity.htc.model.spatial.geometry.Point2

trait HarPoliceMotionPort {
  def police: PoliceState
  def updatePolice(value: PoliceState): Unit
  def tick: Long
  def hold: Option[SpatialActivityHold]
  def available: Boolean
  def move(pending: HarPolicePendingMotion, command: MoveSpatialHold): Unit
  def publish(position: Point2): Unit
  def report(data: Map[String, Any], label: String): Unit
}

/** Local activity motion only: domain admission and collision resolution remain in Link/Node. */
final class HarPoliceMotionHandler(port: HarPoliceMotionPort) {
  private def set(value: HarPoliceMotionState): Unit = port.updatePolice(port.police.copy(harMotion = value))

  def ordered(source: CivilEntityRef, order: HarOfficerOrder): Boolean = {
    val p = port.police; val s = p.harMotion
    if (!p.config.har.exists(_.team.key == source.key) || order.issuedTick != port.tick ||
        order.issuedTick <= s.lastOrderTick) return false
    set(s.copy(lastOrderTick = order.issuedTick, queued = Some(order)))
    dispatch()
    true
  }

  private def dispatch(): Unit = {
    val p = port.police; val s = p.harMotion
    if (s.pending.nonEmpty) return
    s.queued.foreach { order =>
      set(s.copy(queued = None))
      if (order.issuedTick != port.tick || !port.available || port.hold.isEmpty) {
        port.report(Map("tick" -> port.tick, "order_tick" -> order.issuedTick), "har_police_motion_unavailable")
      } else {
        val held = port.hold.get
        val origin = held.placement.footprint.pose.position
        val distance = origin.distance(order.destination)
        val approach = if (distance <= order.stopRangeMeters) origin
          else origin.interpolate(order.destination, (distance - order.stopRangeMeters) / distance)
        val deviation = order.formation.distance(approach)
        val target = if (deviation <= order.maxFormationDeviationMeters) approach
          else order.formation.interpolate(approach, order.maxFormationDeviationMeters / deviation)
        val id = Math.addExact(s.sequence, 1L)
        val pending = HarPolicePendingMotion(order, held, id)
        set(port.police.harMotion.copy(sequence = id, pending = Some(pending)))
        port.move(pending, MoveSpatialHold(held.generation, id, held.placement.revision, target,
          p.config.har.get.speedMetersPerSecond))
      }
    }
  }

  def completed(reply: SpatialHoldMoveReply): Unit = {
    val pending = port.police.harMotion.pending.get
    set(port.police.harMotion.copy(pending = None))
    // Even an occupied/rejected motion has an authoritative, unchanged placement.
    reply.placement.foreach(p => port.publish(p.footprint.pose.position))
    port.report(Map("tick" -> port.tick, "order_tick" -> pending.order.issuedTick,
      "generation" -> pending.order.generation, "status" -> reply.status.toString,
      "distance_m" -> reply.distanceMeters) ++ reply.placement.map(p => Map[String, Any](
        "x_m" -> p.footprint.pose.position.x, "y_m" -> p.footprint.pose.position.y)).getOrElse(Map.empty),
      "har_police_motion_result")
    dispatch()
  }
}
