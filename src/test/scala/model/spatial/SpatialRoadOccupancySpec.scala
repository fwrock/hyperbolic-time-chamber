package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialRoadOccupancySpec extends AnyFlatSpec with Matchers {
  private val topology = SpatialTestNetwork.rectangle(0, 0, 20, 6)
  private val road = SpatialRoadConfig(Point2(0, 1.5), 2)
  private val config = SpatialLinkConfig("road", "0" * 64, road = Some(road))

  "Road footprint projection" should "clip only the portion inside the link at entry and preserve the configured width" in {
    SpatialRoadOccupancy.footprint(road, 20, 0, 4.5) shouldBe None
    val entering = SpatialRoadOccupancy.footprint(road, 20, 2, 4.5).get
    entering.pose.position shouldBe Point2(1, 1.5)
    entering.lengthMeters shouldBe 2.0
    entering.widthMeters shouldBe 2.0
    val full = SpatialRoadOccupancy.footprint(road, 20, 10, 4.5).get
    full.pose.position shouldBe Point2(7.75, 1.5)
    full.lengthMeters shouldBe 4.5
  }

  it should "reject a corridor without complete physical coverage" in {
    SpatialRoadOccupancy.validate(topology, SpatialDomainRef(SpatialDomainKind.Link, 1), road, 20)
    intercept[IllegalArgumentException] {
      SpatialRoadOccupancy.validate(topology, SpatialDomainRef(SpatialDomainKind.Link, 1), road.copy(vehicleWidthMeters = 4), 20)
    }
  }

  "Pedestrian road barriers" should "merge road cells while leaving the sidewalk independent" in {
    val placements = Vector(SpatialTestNetwork.person(1, 2.5, 1.5), SpatialTestNetwork.person(2, 3.5, 1.5),
      SpatialTestNetwork.person(3, 10.5, 4.5))
    val state = SpatialLinkState(config, SpatialSnapshot(placements = placements))
    SpatialRoadOccupancy.barriers(state, topology, 20, 0) shouldBe Vector(SpatialRoadBarrier(2, 4))
    SpatialRoadOccupancy.entryAllowed(state, topology, 20, 5, 4.5, false, 0) shouldBe false
    SpatialRoadOccupancy.entryAllowed(state, topology, 20, 10, 4.5, false, 0) shouldBe true
    SpatialRoadOccupancy.entryAllowed(state, topology, 20, 0, 4.5, true, 0) shouldBe false
  }

  it should "retain a completed crossing's swept cells for its own interval without retaining stale barriers" in {
    val state = SpatialLinkState(config, SpatialSnapshot(tick = 2), sweptPedestrianCells = Vector(SpatialCellId(4, 1)))
    SpatialRoadOccupancy.barriers(state, topology, 20, 2) shouldBe Vector(SpatialRoadBarrier(4, 5))
    SpatialRoadOccupancy.barriers(state, topology, 20, 3) shouldBe empty
  }
}
