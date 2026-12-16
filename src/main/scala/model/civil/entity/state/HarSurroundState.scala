package org.interscity.htc.model.civil.entity.state

final case class HarSurroundConfig(probeDistanceMeters: Double) {
  require(probeDistanceMeters.isFinite && probeDistanceMeters > 0, "invalid HAR cardinal probe distance")
}
enum HarCardinal { case North, East, South, West }
enum HarCardinalObstacle { case Wall, Police }
final case class HarCardinalBlock(direction: HarCardinal, obstacle: HarCardinalObstacle,
  officers: Vector[CivilEntityRef] = Vector.empty)
final case class HarSurroundObservation(blocked: Vector[HarCardinalBlock] = Vector.empty) {
  require(blocked.map(_.direction).distinct.size == blocked.size, "duplicate HAR cardinal direction")
  def surrounded: Boolean = blocked.size >= 3
}
