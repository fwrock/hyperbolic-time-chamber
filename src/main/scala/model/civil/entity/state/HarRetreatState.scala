package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.spatial.geometry.Point2
import org.interscity.htc.model.spatial.walking.SpatialActivityHold

final case class HarRetreatConfig(speedMetersPerSecond: Double) {
  require(speedMetersPerSecond.isFinite && speedMetersPerSecond > 0, "invalid HAR retreat speed")
}
enum HarLocalMotionKind { case Retreat, Flock, AttackApproach }
final case class HarRetreatPending(hold: SpatialActivityHold, motionId: Long, issuedTick: Long,
  target: Point2, speedMetersPerSecond: Double, kind: HarLocalMotionKind = HarLocalMotionKind.Retreat)
final case class HarRetreatReceipt(pending: HarRetreatPending, tick: Long, distanceMeters: Double, displacement: Point2 = Point2(0, 0))
final case class HarRetreatState(sequence: Long = 0, lastAttemptTick: Long = -1,
  pending: Option[HarRetreatPending] = None, lastReceipt: Option[HarRetreatReceipt] = None)
