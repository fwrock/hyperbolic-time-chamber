package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2
import org.interscity.htc.model.spatial.walking.*

trait HarRetreatPort {
  def civil: CivilState
  def updateCivil(s: CivilState): Unit
  def tick: Long
  def hold: Option[SpatialActivityHold]
  def observation: Option[SpatialObservation]
  def available: Boolean
  def owns(target: Point2, domain: SpatialDomainRef): Boolean
  def move(pending: HarRetreatPending, command: MoveSpatialHold): Unit
  def report(data: Map[String, Any], label: String): Unit
}

object HarRetreatPolicy {
  def target(origin: Point2, seen: SpatialObservation, speed: Double): Option[Point2] =
    seen.visible.filter(p => CivilActorClasses.isPolice(p.entity.classType))
      .sortBy(p => (origin.distance(p.footprint.pose.position), p.entity.classType, p.entity.id)).headOption.flatMap { p =>
        val distance = origin.distance(p.footprint.pose.position)
        Option.when(distance > 0)(origin + (origin - p.footprint.pose.position) * (speed / distance))
      }
}

final class HarRetreatHandler(port: HarRetreatPort) {
  def attempt(): Boolean = {
    val c = port.civil; val s = c.harRetreat
    if (s.pending.nonEmpty) return true
    val runtime = c.config.harRuntime
    val kind = c.harState.map(_.mode) match {
      case Some(HarMode.Retreat) if runtime.flatMap(_.retreat).nonEmpty && c.harState.get.energy > 0 => Some(HarLocalMotionKind.Retreat)
      case Some(HarMode.Peaceful) if runtime.flatMap(_.flocking).nonEmpty => Some(HarLocalMotionKind.Flock)
      case Some(HarMode.Violent) if runtime.flatMap(_.attack).nonEmpty && c.harState.get.energy > 0 &&
          c.harAttack.target.nonEmpty && c.harRuntime.attackCandidates.exists(_.entity.key == c.harAttack.target.get.key) => Some(HarLocalMotionKind.AttackApproach)
      case _ => None
    }
    if (kind.isEmpty || c.harRuntime.phase != HarRuntimePhase.Running || c.harRuntime.lastWakeTick != port.tick ||
        c.harRuntime.pending.nonEmpty || c.harCapture.pending.nonEmpty || c.harCapture.captured.nonEmpty ||
        s.lastAttemptTick == port.tick || !port.available || port.hold.isEmpty ||
        c.harRuntime.mobilityWakeTick.exists(_ <= port.tick + 1) ||
        port.tick + 1 >= c.config.harRuntime.get.endTick) return false
    port.updateCivil(c.copy(harRetreat = s.copy(lastAttemptTick = port.tick)))
    val held = port.hold.get
    val origin = held.placement.footprint.pose.position
    val speed = if (kind.get == HarLocalMotionKind.Retreat) runtime.get.retreat.get.speedMetersPerSecond
      else if (kind.get == HarLocalMotionKind.Flock) runtime.get.flocking.get.speedMetersPerSecond
      else runtime.get.attack.get.approachSpeedMetersPerSecond
    val label = if (kind.get == HarLocalMotionKind.Retreat) "har_retreat" else if (kind.get == HarLocalMotionKind.Flock) "har_flock" else "har_attack_approach"
    val target = port.observation.filter(o => o.asOfTick == port.tick - 1 && o.status == SpatialObservationStatus.Complete)
      .flatMap(o => if (kind.get == HarLocalMotionKind.Retreat) HarRetreatPolicy.target(origin, o, speed)
        else if (kind.get == HarLocalMotionKind.Flock) HarSocialPolicy.flock(origin, runtime.get.flocking.get, c.harRuntime.flockNeighbors)
        else c.harRuntime.attackCandidates.find(_.entity.key == c.harAttack.target.get.key).flatMap { candidate =>
          val d = origin.distance(candidate.position)
          Option.when(d > runtime.get.attack.get.rangeMeters)(origin + (candidate.position - origin) *
            (math.min(speed, d - runtime.get.attack.get.rangeMeters) / d))
        })
    target match {
      case None => false
      case Some(point) if !port.owns(point, held.domain) =>
        port.report(Map("tick" -> port.tick, "reason" -> "DomainBoundary", "x_m" -> origin.x, "y_m" -> origin.y), s"${label}_blocked")
        false
      case Some(point) =>
        val id = Math.addExact(s.sequence, 1)
        val pending = HarRetreatPending(held, id, port.tick, point, speed, kind.get)
        port.updateCivil(port.civil.copy(harRetreat = port.civil.harRetreat.copy(sequence = id, pending = Some(pending))))
        port.move(pending, MoveSpatialHold(held.generation, id, held.placement.revision, point, speed))
        true
    }
  }
  /** The actor authenticates and applies the domain placement before this accounting step. */
  def completed(reply: SpatialHoldMoveReply): Unit = {
    val c = port.civil; val p = c.harRetreat.pending.get
    val distance = if (reply.status == SpatialWalkStatus.Holding) reply.distanceMeters else 0.0
    val seconds = distance / p.speedMetersPerSecond
    require(seconds.isFinite && seconds >= 0 && seconds <= 1 + 1e-9, "HAR retreat exceeds one physical interval")
    val energyBefore = c.harState.get.energy
    val retreat = p.kind == HarLocalMotionKind.Retreat
    val spent = if (retreat) c.harState.get.config.retreatEnergyPerSecond * math.min(seconds, 1.0) else 0.0
    require(spent.isFinite && (energyBefore - spent).isFinite, "HAR retreat energy overflow")
    val state = c.harState.get
    val next = state.copy(energy = energyBefore - spent,
      beliefs = state.beliefs.copy(triedRetreat = state.beliefs.triedRetreat || (retreat && distance > 0)))
    val displacement = if (distance > 0) reply.placement.map(_.footprint.pose.position - p.hold.placement.footprint.pose.position)
      .getOrElse(Point2(0, 0)) else Point2(0, 0)
    port.updateCivil(c.copy(harState = Some(next), harRetreat = c.harRetreat.copy(pending = None,
      lastReceipt = Some(HarRetreatReceipt(p, reply.tick, distance, displacement)))))
    port.report(Map("tick" -> port.tick, "issued_tick" -> p.issuedTick, "motion_id" -> p.motionId,
      "status" -> reply.status.toString, "distance_m" -> distance, "seconds" -> math.min(seconds, 1.0),
      "energy_before" -> energyBefore, "energy" -> next.energy,
      "origin_x_m" -> p.hold.placement.footprint.pose.position.x, "origin_y_m" -> p.hold.placement.footprint.pose.position.y) ++
      reply.placement.map(q => Map[String, Any]("x_m" -> q.footprint.pose.position.x, "y_m" -> q.footprint.pose.position.y)).getOrElse(Map.empty),
      if (retreat) "har_retreat_result" else if (p.kind == HarLocalMotionKind.Flock) "har_flock_result" else "har_attack_approach_result")
  }
}
