package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialDomainOccupancySpec extends AnyFlatSpec with Matchers {
  import SpatialTestNetwork.*

  private val link = SpatialDomainRef(SpatialDomainKind.Link, 1L)
  private val node = SpatialDomainRef(SpatialDomainKind.Node, 1L)
  private val network = SpatialTopology.prepare(SpatialTopologyDefinition(
    1, "local-metric:domain-test", SpatialGrid(Point2(0, 0), 1.0), Vector(
      SpatialSurface("road", link, ConvexArea.rectangle(0, 0, 6, 4)),
      SpatialSurface("junction", node, ConvexArea.rectangle(2, 0, 4, 4)))))

  private def intent(p: SpatialPlacement, x: Double, y: Double): SpatialMotionIntent =
    SpatialMotionIntent(p.entity, p.revision, Pose2(Point2(x, y)))

  "Domain occupancy" should "allow local movement and conserve the source when entry into the node needs transfer" in {
    val kernel = new SpatialOccupancy(network, Some(link))
    val p = person(1, 0.5, 1.5)
    val state = snapshot(kernel, p)
    kernel.resolve(state, Vector(intent(p, 1.5, 1.5)), 1).accepted shouldBe Vector(p.entity)
    val denied = kernel.resolve(state, Vector(intent(p, 2.5, 1.5)), 1)
    denied.rejected shouldBe Vector(SpatialFailure(SpatialRejection.OutsideDomain, p.entity))
    denied.snapshot.placements shouldBe state.placements
    denied.snapshot.tick shouldBe 1L
  }

  it should "check the swept path even when both endpoint cells belong to the same link" in {
    val kernel = new SpatialOccupancy(network, Some(link))
    val p = person(1, 0.5, 1.5)
    val state = snapshot(kernel, p)
    val result = kernel.resolve(state, Vector(intent(p, 4.5, 1.5)), 1)
    result.accepted shouldBe empty
    result.rejected.head.reason shouldBe SpatialRejection.OutsideDomain
    result.snapshot.placements shouldBe state.placements
  }

  it should "enforce the entire vehicle footprint rather than only its centre" in {
    val kernel = new SpatialOccupancy(network, Some(link))
    val car = SpatialPlacement(SpatialEntityRef("car", 1), VehicleFootprint(Pose2(Point2(1.5, 1.5)), 2, 1))
    kernel.add(SpatialSnapshot(), car).left.toOption.get.reason shouldBe SpatialRejection.OutsideDomain
    val local = car.copy(footprint = VehicleFootprint(Pose2(Point2(1, 1.5)), 2, 1))
    val state = snapshot(kernel, local)
    kernel.resolve(state, Vector(intent(local, 1.5, 1.5)), 1).rejected.head.reason shouldBe
      SpatialRejection.OutsideDomain
  }

  it should "distinguish link and node ownership even when their numeric IDs match" in {
    val kernel = new SpatialOccupancy(network, Some(node))
    val p = person(1, 2.5, 1.5)
    val state = snapshot(kernel, p)
    kernel.resolve(state, Vector(intent(p, 3.5, 1.5)), 1).accepted shouldBe Vector(p.entity)
    kernel.add(state, person(2, 1.5, 1.5)).left.toOption.get.reason shouldBe SpatialRejection.OutsideDomain
    kernel.occupiedCells(SpatialSnapshot(placements = Vector(person(3, 0.5, 1.5))))
      .left.toOption.get.reason shouldBe SpatialRejection.OutsideDomain
  }

  it should "keep the unscoped kernel usable for whole-network geometry tests" in {
    val kernel = new SpatialOccupancy(network)
    val p = person(1, 0.5, 1.5)
    val state = snapshot(kernel, p)
    kernel.resolve(state, Vector(intent(p, 4.5, 1.5)), 1).accepted shouldBe Vector(p.entity)
    val local = new SpatialOccupancy(network, Some(link))
    local.resolve(state, Vector(intent(p, -1.5, 1.5)), 1).rejected.head.reason shouldBe
      SpatialRejection.OutsideSurface
  }

  it should "reject a domain absent from the topology before processing occupants" in {
    an[IllegalArgumentException] should be thrownBy
      new SpatialOccupancy(network, Some(SpatialDomainRef(SpatialDomainKind.Link, 99L)))
  }
}
