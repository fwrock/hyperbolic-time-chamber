package org.interscity.htc.model.spatial

import com.fasterxml.jackson.annotation.{JsonSubTypes, JsonTypeInfo}
import org.interscity.htc.model.spatial.geometry.*

final case class SpatialEntityRef(classType: String, id: Long) {
  require(classType != null && classType.nonEmpty, "spatial entity needs its model class identity")
}

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes(Array(
  new JsonSubTypes.Type(value = classOf[PedestrianFootprint], name = "pedestrian"),
  new JsonSubTypes.Type(value = classOf[VehicleFootprint], name = "vehicle")
))
sealed trait SpatialFootprint {
  def pose: Pose2
  def at(next: Pose2): SpatialFootprint
}

final case class PedestrianFootprint(pose: Pose2) extends SpatialFootprint {
  def at(next: Pose2): PedestrianFootprint = copy(pose = next)
}

final case class VehicleFootprint(pose: Pose2, lengthMeters: Double, widthMeters: Double) extends SpatialFootprint {
  require(lengthMeters.isFinite && lengthMeters > 0.0 && widthMeters.isFinite && widthMeters > 0.0,
    "vehicle dimensions must be finite positive metres")
  def at(next: Pose2): VehicleFootprint = copy(pose = next)
  def polygon: ConvexArea = ConvexArea.vehicle(pose, lengthMeters, widthMeters)
}

final case class SpatialPlacement(entity: SpatialEntityRef, footprint: SpatialFootprint, revision: Long = 0L) {
  require(revision >= 0, "negative location revision")
}

final case class SpatialSnapshot(revision: Long = 0L, tick: Long = 0L, placements: Vector[SpatialPlacement] = Vector.empty) {
  require(revision >= 0 && tick >= 0, "negative spatial snapshot version or time")
  require(placements.map(_.entity).distinct.size == placements.size, "duplicate entity in spatial snapshot")
}

final case class SpatialMotionIntent(entity: SpatialEntityRef, expectedLocationRevision: Long, destination: Pose2) {
  require(expectedLocationRevision >= 0, "negative expected location revision")
}

enum SpatialRejection {
  case UnknownEntity, DuplicateEntity, DuplicateIntent, StaleRevision, OutsideSurface, CellBudgetExceeded
  case Occupied, TrajectoryConflict, OutsideDomain
}

final case class SpatialFailure(reason: SpatialRejection, entity: SpatialEntityRef)
final case class SpatialMovementResult(
  snapshot: SpatialSnapshot,
  accepted: Vector[SpatialEntityRef],
  rejected: Vector[SpatialFailure]
)
