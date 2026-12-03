package org.interscity.htc.model.disruption

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RoadDisruptionSpec extends AnyFlatSpec with Matchers {
  "Disruption progress" should "retain a slowdown that ended before the next vehicle wake" in {
    val events = List(RoadDisruption("flood", 30, 60, speedFactor = 0.5))
    RoadDisruption.progress(events, 2, 0, 100) shouldBe 85.0
    RoadDisruption.nextEvaluation(events, 2, 0, 100, 100) shouldBe Some(115L)
    RoadDisruption.nextEvaluation(events, 2, 0, 100, 115) shouldBe Some(115L)
  }

  it should "stop existing traffic for a passage blockage, but let entrance-only closures drain" in {
    val closed = List(RoadDisruption("gate", 10, 40, closeEntry = true))
    RoadDisruption.conditions(closed, 1, 10).entryAllowed shouldBe false
    RoadDisruption.progress(closed, 1, 0, 50) shouldBe 50.0
    val stopped = closed.map(_.copy(blockPassage = true))
    RoadDisruption.progress(stopped, 1, 0, 50) shouldBe 20.0
    RoadDisruption.nextEvaluation(stopped, 1, 0, 50, 20) shouldBe Some(40L)
  }

  it should "compose overlapping lane closures and reopen only when passage exists" in {
    val events = List(RoadDisruption("left", 10, 30, closedLanes = List(0)),
      RoadDisruption("right", 20, 40, closedLanes = List(1)))
    RoadDisruption.conditions(events, 2, 15).entryAllowed shouldBe true
    RoadDisruption.conditions(events, 2, 25).movementFactor shouldBe 0.0
    RoadDisruption.conditions(events, 2, 30).entryAllowed shouldBe true
    RoadDisruption.conditions(events, 2, 40).activeIds shouldBe Nil
  }

  it should "apply the strictest speed factor once, independently of event order" in {
    val events = List(RoadDisruption("a", 0, 20, speedFactor = 0.5), RoadDisruption("b", 0, 10, speedFactor = 0.25))
    RoadDisruption.progress(events, 1, 0, 20) shouldBe 7.5
    RoadDisruption.progress(events.reverse, 1, 0, 20) shouldBe 7.5
  }

  it should "keep already completed vehicles eligible when a later blockage starts" in {
    RoadDisruption.nextEvaluation(List(RoadDisruption("late", 20, 80, blockPassage = true)),
      1, 0, 10, 30) shouldBe Some(30L)
  }

  "Disruption validation" should "reject invalid intervals, factors, lanes and duplicate IDs" in {
    intercept[IllegalArgumentException](RoadDisruption("a", 10, 10))
    intercept[IllegalArgumentException](RoadDisruption("a", 0, 10, speedFactor = Double.NaN))
    intercept[IllegalArgumentException](RoadDisruption("a", 0, 10, speedFactor = 0))
    intercept[IllegalArgumentException](RoadDisruption.validate(List(RoadDisruption("a", 0, 10, closedLanes = List(2))), 2))
    intercept[IllegalArgumentException](RoadDisruption.validate(List.fill(2)(RoadDisruption("a", 0, 10)), 2))
    intercept[IllegalArgumentException](DisruptionPolicy(reconsiderAfterTicks = 0))
  }
}
