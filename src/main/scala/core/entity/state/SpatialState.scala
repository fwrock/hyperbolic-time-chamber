package org.interscity.htc
package core.entity.state

final case class SpatialPosition(x: Double, y: Double) {
  require(x.isFinite && y.isFinite, "spatial coordinates must be finite")
}

object SpatialPosition {
  def midpoint(from: SpatialPosition, to: SpatialPosition): SpatialPosition =
    SpatialPosition(from.x / 2.0 + to.x / 2.0, from.y / 2.0 + to.y / 2.0)
}

/** Positions in the coordinate system of the scenario's node catalog.
  * A missing reference leaves the position unresolved so callers can handle it explicitly.
  */
trait SpatialState { self: BaseState =>
  /** Stable anchor, available before actor initialization. */
  def initialSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition]

  /** Position derived from this snapshot of the simulation state. */
  def currentSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    initialSpatialPosition(nodePosition)
}

trait SpatialNodeState extends SpatialState { self: BaseState =>
  def nodeSpatialPosition: Option[SpatialPosition]

  final override def initialSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    nodeSpatialPosition
}
