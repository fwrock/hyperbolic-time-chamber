package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialGeometrySpec extends AnyFlatSpec with Matchers {
  "Metric geometry" should "clip a segment crossing a patch and accept either vertex orientation" in {
    val area = ConvexArea.rectangle(0, 0, 4, 2)
    area.segmentInterval(Point2(-2, 1), Point2(6, 1)) shouldBe Some(TimeSpan(0.25, 0.75))
    ConvexArea(area.vertices.reverse).segmentInterval(Point2(-2, 1), Point2(6, 1)) shouldBe Some(TimeSpan(0.25, 0.75))
    area.segmentInterval(Point2(-2, 3), Point2(6, 3)) shouldBe None
  }

  it should "cover a line across adjacent patches without treating endpoints alone as sufficient" in {
    val left = ConvexArea.rectangle(0, 0, 2, 2)
    val right = ConvexArea.rectangle(2, 0, 4, 2)
    ConvexArea.segmentCovered(Point2(0.5, 1), Point2(3.5, 1), Vector(left, right), 1e-9) shouldBe true
    val separated = ConvexArea.rectangle(3, 0, 4, 2)
    ConvexArea.segmentCovered(Point2(0.5, 1), Point2(3.5, 1), Vector(left, separated), 1e-9) shouldBe false
  }

  it should "reject a shortcut across the empty corner of an L-shaped surface union" in {
    val patches = Vector(ConvexArea.rectangle(0, 0, 6, 2), ConvexArea.rectangle(4, 0, 6, 6))
    ConvexArea.segmentCovered(Point2(1, 1), Point2(5, 5), patches, 1e-9) shouldBe false
    ConvexArea.segmentCovered(Point2(4.5, 1), Point2(5, 5), patches, 1e-9) shouldBe true
  }

  it should "distinguish positive overlap from touching boundaries" in {
    val cell = ConvexArea.rectangle(0, 0, 1, 1)
    cell.overlapsInterior(ConvexArea.rectangle(1, 0, 2, 1), 1e-9) shouldBe false
    cell.overlapsInterior(ConvexArea.rectangle(0.5, 0.5, 2, 2), 1e-9) shouldBe true
  }

  it should "detect intermediate occupancy during translation even when both endpoint footprints are clear" in {
    val body = ConvexArea.rectangle(0, 0, 2, 1)
    val obstacle = ConvexArea.rectangle(3, 0, 4, 1)
    body.overlapsInterior(obstacle, 1e-9) shouldBe false
    val interval = body.translatingInterval(obstacle, Point2(5, 0), 1e-9).get
    interval.begin shouldBe (0.2 +- 1e-8)
    interval.end shouldBe (0.8 +- 1e-8)
  }

  it should "reject invalid, degenerate, self-crossed or nonconvex input" in {
    an[IllegalArgumentException] should be thrownBy Point2(Double.NaN, 0)
    an[IllegalArgumentException] should be thrownBy Pose2(Point2(0, 0), Double.PositiveInfinity)
    an[IllegalArgumentException] should be thrownBy ConvexArea(Vector(Point2(0, 0), Point2(1, 0), Point2(2, 0)))
    an[IllegalArgumentException] should be thrownBy ConvexArea(Vector(Point2(0, 0), Point2(2, 2), Point2(0, 2), Point2(2, 0)))
    an[IllegalArgumentException] should be thrownBy ConvexArea(Vector(Point2(0, 0), Point2(2, 0), Point2(1, 0.5), Point2(2, 2), Point2(0, 2)))
  }

  it should "match direct overlap checks throughout seeded oriented-box translations" in {
    val random = new scala.util.Random(71)
    val cell = ConvexArea.rectangle(-1.5, -1.5, 0.5, 0.5)
    for (_ <- 0 until 80) {
      val start = Point2(random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3)
      val end = Point2(random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3)
      val heading = random.nextDouble() * 2 * math.Pi
      val length = 1 + random.nextDouble() * 3
      val width = 0.5 + random.nextDouble()
      val body = ConvexArea.vehicle(Pose2(start, heading), length, width)
      val interval = body.translatingInterval(cell, end - start, 1e-9)
      for (step <- 0 to 20) {
        val time = step / 20.0
        val direct = ConvexArea.vehicle(Pose2(start.interpolate(end, time), heading), length, width)
          .overlapsInterior(cell, 1e-9)
        val clipped = interval.exists(span => span.begin <= time && time <= span.end)
        clipped shouldBe direct
      }
    }
  }
}
