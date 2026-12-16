package org.interscity.htc.model.spatial

import java.nio.file.{Files, Paths}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*

private[spatial] object SpatialTestNetwork {
  val definition: SpatialTopologyDefinition = JsonUtil.fromJson[SpatialTopologyDefinition](
    Files.readString(Paths.get("docs/examples/civil/spatial/street-junction.json")))
  val topology: SpatialTopology = SpatialTopology.prepare(definition)

  def rectangle(minX: Double, minY: Double, maxX: Double, maxY: Double): SpatialTopology =
    SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:test", SpatialGrid(Point2(0, 0), 1.0),
      Vector(SpatialSurface("road", SpatialDomainRef(SpatialDomainKind.Link, 1L),
        ConvexArea.rectangle(minX, minY, maxX, maxY)))))

  def person(id: Long, x: Double, y: Double): SpatialPlacement =
    SpatialPlacement(SpatialEntityRef("person", id), PedestrianFootprint(Pose2(Point2(x, y))))

  def snapshot(kernel: SpatialOccupancy, placements: SpatialPlacement*): SpatialSnapshot =
    placements.foldLeft(SpatialSnapshot())((state, p) => kernel.add(state, p).toOption.get)
}
