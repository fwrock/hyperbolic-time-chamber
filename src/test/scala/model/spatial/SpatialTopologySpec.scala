package org.interscity.htc.model.spatial

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialTopologySpec extends AnyFlatSpec with Matchers {
  "Spatial topology" should "load the metric street/junction fixture with one owner per whole cell" in {
    val topology = SpatialTestNetwork.topology
    topology.cells.size shouldBe 112
    topology.cells.values.count(_.owner.kind == SpatialDomainKind.Node) shouldBe 16
    topology.cellAt(Point2(9.5, 1.5)).get.owner shouldBe SpatialDomainRef(SpatialDomainKind.Node, 2)
    topology.cellAt(Point2(10.5, 8.5)).get.owner shouldBe SpatialDomainRef(SpatialDomainKind.Link, 12)
    topology.cellAt(Point2(2.5, 8.5)) shouldBe None
    topology.cellAt(Point2(20, 1)) shouldBe None
  }

  it should "discard incomplete border cells instead of assigning fractional human capacity" in {
    val topology = SpatialTestNetwork.rectangle(0, 0, 2.2, 1.5)
    topology.cells.size shouldBe 2
    topology.discardedBorderCells shouldBe 4
    topology.cellAt(Point2(2.1, 0.5)) shouldBe None
  }

  it should "deduplicate surface aliases of one physical owner and give the junction ownership of its patch" in {
    val road = SpatialSurface("road", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(0, 0, 4, 2))
    val node = SpatialSurface("junction", SpatialDomainRef(SpatialDomainKind.Node, 5), ConvexArea.rectangle(2, 0, 4, 2))
    val definition = SpatialTopologyDefinition(1, "local-metric:test", SpatialGrid(Point2(0, 0), 1),
      Vector(road, road.copy(id = "route-alias"), node))
    val topology = SpatialTopology.prepare(definition)
    topology.cells.size shouldBe 8
    topology.cells.values.count(_.owner.kind == SpatialDomainKind.Node) shouldBe 4
  }

  it should "reject ambiguous ownership rather than duplicating capacity for opposite direction links" in {
    val surface = SpatialSurface("a", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(0, 0, 2, 2))
    val definition = SpatialTopologyDefinition(1, "local-metric:test", SpatialGrid(Point2(0, 0), 1),
      Vector(surface, surface.copy(id = "b", owner = SpatialDomainRef(SpatialDomainKind.Link, 2))))
    an[IllegalArgumentException] should be thrownBy SpatialTopology.prepare(definition)
  }

  it should "make the physical capacity depend on cell size and keep negative indices stable" in {
    val coarse = SpatialTestNetwork.rectangle(-2, -2, 2, 2)
    val fine = SpatialTopology.prepare(coarse.definition.copy(grid = coarse.grid.copy(cellSizeMeters = 0.5)))
    coarse.cells.size shouldBe 16
    fine.cells.size shouldBe 64
    coarse.grid.cellAt(Point2(-0.1, -0.1)) shouldBe SpatialCellId(-1, -1)
    coarse.grid.cellAt(Point2(0, 0)) shouldBe SpatialCellId(0, 0)
  }

  it should "fail before allocating an unbounded raster and reject unsupported or empty topology definitions" in {
    val definition = SpatialTestNetwork.topology.definition
    an[IllegalArgumentException] should be thrownBy SpatialTopology.prepare(definition.copy(maxCandidateCells = 10))
    an[IllegalArgumentException] should be thrownBy definition.copy(version = 2)
    an[IllegalArgumentException] should be thrownBy definition.copy(coordinateSystem = "EPSG:4326")
    an[IllegalArgumentException] should be thrownBy definition.copy(surfaces = Vector.empty)
    an[IllegalArgumentException] should be thrownBy SpatialGrid(Point2(0, 0), 0)
    an[IllegalArgumentException] should be thrownBy SpatialGrid(Point2(0, 0), 1, toleranceMeters = 1)
    SpatialTestNetwork.topology.cellAt(Point2(Double.MaxValue, Double.MaxValue)) shouldBe None
  }

  it should "round-trip topology and a typed snapshot while preserving 64-bit entity identities" in {
    val definition = SpatialTestNetwork.definition
    JsonUtil.fromJson[SpatialTopologyDefinition](JsonUtil.toJson(definition)) shouldBe definition
    val large = 9223372036854770000L
    val state = SpatialSnapshot(9, 15, Vector(
      SpatialTestNetwork.person(large, 0.5, 0.5),
      SpatialPlacement(SpatialEntityRef("car", large), VehicleFootprint(Pose2(Point2(4, 2)), 4, 2), 7)))
    JsonUtil.fromJson[SpatialSnapshot](JsonUtil.toJson(state)) shouldBe state
  }
}
