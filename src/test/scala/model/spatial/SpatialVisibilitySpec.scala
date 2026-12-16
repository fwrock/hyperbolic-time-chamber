package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialVisibilitySpec extends AnyFlatSpec with Matchers {
  "Spatial visibility" should "see along the street and through an open junction at the range boundary" in {
    val vision = new SpatialVisibility(SpatialTestNetwork.topology)
    vision.visible(Point2(2.5, 1.5), Point2(18.5, 1.5), 16) shouldBe true
    vision.visible(Point2(2.5, 1.5), Point2(18.5, 1.5), 15.9) shouldBe false
    vision.visible(Point2(6.5, 1.5), Point2(10.5, 5.5), 10) shouldBe true
  }

  it should "hide nearby agents around a corner and reject positions outside the usable network" in {
    val vision = new SpatialVisibility(SpatialTestNetwork.topology)
    vision.visible(Point2(2.5, 1.5), Point2(10.5, 10.5), 20) shouldBe false
    vision.visible(Point2(2.5, 1.5), Point2(2.5, 6.5), 20) shouldBe false
    vision.visible(Point2(2.5, 1.5), Point2(2.5, 1.5), 0) shouldBe true
  }

  it should "precompute centre visibility consistently with direct geometry queries and enforce a bounded pair budget" in {
    val topology = SpatialTestNetwork.topology
    val vision = new SpatialVisibility(topology)
    val index = vision.precomputeCellCenters(4, maxCandidatePairs = 10000)
    topology.cells.keys.foreach { origin =>
      val expected = topology.cells.keys.filter(target =>
        vision.visible(topology.grid.center(origin), topology.grid.center(target), 4)).toSet
      index(origin).toSet shouldBe expected
    }
    an[IllegalArgumentException] should be thrownBy vision.precomputeCellCenters(4, maxCandidatePairs = 1)
  }

  it should "reject invalid ranges instead of silently publishing an empty observation" in {
    val vision = new SpatialVisibility(SpatialTestNetwork.topology)
    an[IllegalArgumentException] should be thrownBy vision.visible(Point2(0.5, 0.5), Point2(1.5, 0.5), -1)
    an[IllegalArgumentException] should be thrownBy vision.precomputeCellCenters(Double.NaN, 100)
  }
}
