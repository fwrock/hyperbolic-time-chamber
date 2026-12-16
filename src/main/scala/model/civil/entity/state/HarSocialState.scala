package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.spatial.geometry.Point2

final case class HarContagionConfig(charisma: Double, receptivity: Double, threshold: Double) {
  require(Vector(charisma, receptivity, threshold).forall(HarConfig.unit), "invalid HAR contagion parameters")
}
final case class HarFlockingConfig(speedMetersPerSecond: Double, neighborRangeMeters: Double,
  separationMeters: Double, separationWeight: Double, cohesionWeight: Double, imitationWeight: Double) {
  require(Vector(speedMetersPerSecond, neighborRangeMeters, separationMeters).forall(v => v.isFinite && v > 0),
    "invalid HAR flocking distance or speed")
  require(separationMeters <= neighborRangeMeters, "HAR separation exceeds neighbor range")
  require(Vector(separationWeight, cohesionWeight, imitationWeight).forall(v => v.isFinite && v >= 0) &&
    Vector(separationWeight, cohesionWeight, imitationWeight).exists(_ > 0), "invalid HAR flocking weights")
}
/** Presence-only emotions: HAR's liking equation deliberately omits BEN intensities and decay. */
final case class HarSocialSignal(velocity: Point2 = Point2(0, 0), emotions: Vector[HarEmotionSignal] = Vector.empty,
  charisma: Option[Double] = None, attackTarget: Option[CivilEntityRef] = None) {
  require(charisma.forall(HarConfig.unit) && emotions.size <= 256, "invalid HAR social signal")
}
final case class HarFlockNeighbor(entity: CivilEntityRef, position: Point2, velocity: Point2)
