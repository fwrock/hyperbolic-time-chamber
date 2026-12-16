package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.spatial.walking.SpatialLinkConfig
import org.interscity.htc.model.spatial.geometry.Point2
import org.interscity.htc.model.spatial.SpatialDomainRef

/** Explicit trajectory fixture for the local-motion port; not a social behavior model. */
final case class CivilSiteMotionConfig(waypoints: Vector[Point2], intervalTicks: Long = 1L, loop: Boolean = false) {
  require(waypoints.nonEmpty && waypoints.size <= 256, "site motion needs a bounded nonempty trajectory")
  require(intervalTicks > 0, "site motion interval must be positive")
}
final case class CivilPendingSiteMotion(domain: SpatialDomainRef, generation: Long, motionId: Long,
  target: Point2, expectedRevision: Long)

final case class CivilSpatialLinkAlias(routeLinkId: Long, physicalLinkId: Long)
final case class CivilSpatialConfig(topology: SpatialLinkConfig, speedMetersPerSecond: Double = 1.4,
  linkAliases: Vector[CivilSpatialLinkAlias] = Vector.empty, maxSearchCells: Int = 100000,
  destinationPoint: Option[Point2] = None, siteMotion: Option[CivilSiteMotionConfig] = None) {
  require(topology.road.isEmpty && topology.junction.isEmpty, "civil routing references topology, not a road or junction envelope")
  require(speedMetersPerSecond.isFinite && speedMetersPerSecond > 0, "invalid civil walking speed")
  require(linkAliases.map(_.routeLinkId).distinct.size == linkAliases.size, "duplicate civil physical-link alias")
  require(maxSearchCells > 0, "civil spatial routing needs a positive search budget")
  def physicalLink(id: Long): Long = linkAliases.find(_.routeLinkId == id).map(_.physicalLinkId).getOrElse(id)
}
