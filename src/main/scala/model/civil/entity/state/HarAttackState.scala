package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2
import org.interscity.htc.model.spatial.walking.*

final case class HarAttackConfig(rangeMeters: Double, damagePerSecond: Double, approachSpeedMetersPerSecond: Double, maxTargets: Int = 256) {
  require(maxTargets > 0 && maxTargets <= 256, "invalid HAR attack target budget")
  require(Vector(rangeMeters, damagePerSecond, approachSpeedMetersPerSecond).forall(v => v.isFinite && v > 0), "invalid HAR attack parameters")
}
final case class HarAttackPending(target: CivilEntityRef, command: HarPhysicalAttack)
final case class HarAttackState(sequence: Long = 0, lastAttemptTick: Long = -1,
  target: Option[CivilEntityRef] = None, pending: Option[HarAttackPending] = None)
final case class HarImpactConfig(contactRangeMeters: Double, maxPending: Int = 32, maxAttackers: Int = 256) {
  require(contactRangeMeters.isFinite && contactRangeMeters > 0 && maxPending > 0 && maxPending <= 256 &&
    maxAttackers > 0 && maxAttackers <= 256, "invalid HAR impact parameters")
}
final case class HarImpactRoute(attacker: CivilEntityRef, requestSeq: Long)
final case class HarImpactPending(id: Long, command: HarPhysicalAttack, routes: Vector[HarImpactRoute], spatial: PendingSpatialObservation)
final case class HarImpactReceipt(attacker: CivilEntityRef, command: HarPhysicalAttack, result: HarAttackResult)
final case class HarImpactState(sequence: Long = 0, pending: Vector[HarImpactPending] = Vector.empty,
  receipts: Vector[HarImpactReceipt] = Vector.empty, totalDamage: Double = 0)

enum HarItemPhase { case Waiting, Admitting, Active, Releasing, Removed, Closed }
final case class HarItemLinkEndpoints(originNodeId: Long, destinationNodeId: Long)
final case class DamageableItemState(startTick: Long = 0, scheduleOnTimeManager: Boolean = true,
  endTick: Long, domain: SpatialDomainRef, position: Point2, topology: SpatialLinkConfig,
  resistance: Double, respawnDelayTicks: Long, impact: HarImpactConfig, linkEndpoints: Option[HarItemLinkEndpoints] = None,
  phase: HarItemPhase = HarItemPhase.Waiting, generation: Long = 0,
  hold: Option[SpatialActivityHold] = None, remainingResistance: Option[Double] = None,
  nextWakeTick: Option[Long] = None, wakeSuspended: Boolean = false, hits: HarImpactState = HarImpactState())
  extends BaseState(startTick = startTick, scheduleOnTimeManager = scheduleOnTimeManager) {
  require(domain.kind != SpatialDomainKind.Link || linkEndpoints.nonEmpty, "HAR item on a link requires its actual endpoints")
  require(startTick >= 0 && endTick > startTick && resistance.isFinite && resistance > 0 && respawnDelayTicks > 0,
    "invalid HAR damageable item lifetime or resistance")
}
