package org.interscity.htc.model.civil

import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class HarSurroundSpec extends AnyFlatSpec with Matchers {
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private def topology(surfaces: Vector[SpatialSurface]) = SpatialTopology.prepare(SpatialTopologyDefinition(1,
    "local-metric:surround", SpatialGrid(Point2(0, 0), 0.25), surfaces))
  private val open = topology(Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 4, 4))))
  private val origin = Point2(1.125, 1.125)
  private def police(id: Long, x: Double, y: Double) = SpatialPlacement(
    SpatialEntityRef(CivilActorClasses.police("hybrid"), id), PedestrianFootprint(Pose2(Point2(x, y))))
  private def seen(values: Vector[SpatialPlacement], at: Point2 = origin) =
    SpatialObservation(1, 3, SpatialObservationStatus.Complete, at, values)
  private val config = HarSurroundConfig(0.25)
  "HAR surround" should "require three distinct cardinal directions rather than three nearby police" in {
    val east = police(1, 1.375, 1.125); val north = police(2, 1.125, 1.375); val west = police(3, 0.875, 1.125)
    HarSurroundPolicy.observe(config, seen(Vector(east, north)), open).surrounded shouldBe false
    val result = HarSurroundPolicy.observe(config, seen(Vector(east, north, west)), open)
    result.surrounded shouldBe true
    result.blocked.map(_.direction).toSet shouldBe Set(HarCardinal.East, HarCardinal.North, HarCardinal.West)
    HarSurroundPolicy.observe(config, seen(Vector(east, police(2, 1.625, 1.125), police(3, 1.875, 1.125))), open)
      .blocked.size shouldBe 1
    HarSurroundPolicy.observe(config, seen(Vector(police(1, 1.375, 1.375))), open).blocked shouldBe empty
  }
  it should "combine walls and police and leave a contiguous domain boundary traversable" in {
    val corridor = topology(Vector(SpatialSurface("corridor", domain, ConvexArea.rectangle(0, 0, 0.25, 4))))
    val point = Point2(0.125, 1.125)
    val result = HarSurroundPolicy.observe(config, seen(Vector(police(1, 0.125, 1.375)), point), corridor)
    result.surrounded shouldBe true
    result.blocked.count(_.obstacle == HarCardinalObstacle.Wall) shouldBe 2
    val joined = topology(Vector(SpatialSurface("node", domain, ConvexArea.rectangle(0, 0, 1.25, 4)),
      SpatialSurface("link", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(1.25, 0, 4, 4))))
    HarSurroundPolicy.observe(config, seen(Vector.empty), joined).blocked shouldBe empty
  }
  it should "ignore ordinary pedestrians and beyond-probe officers and clear a disappeared enclosure in the next core frame" in {
    val near = Vector(police(1, 1.375, 1.125), police(2, 1.125, 1.375), police(3, 0.875, 1.125))
    val ordinary = near.map(p => p.copy(entity = p.entity.copy(classType = CivilActorClasses.civilian("hybrid"))))
    HarSurroundPolicy.observe(config, seen(ordinary), open).blocked shouldBe empty
    HarSurroundPolicy.observe(config, seen(Vector(police(1, 1.625, 1.125))), open).blocked shouldBe empty
    val c = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous)
    val enclosed = HarSurroundPolicy.observe(config, seen(near), open)
    val frame = HarRuntimeFrame.build(c, seen(near), Vector.empty, surround = enclosed)
    frame.events.count(_.kind == HarEventKind.Surrounded) shouldBe 1
    val first = HarCore.step(HarInitialization.initialize(c.individual, 1).copy(mode = HarMode.Retreat, energy = 0), frame).toOption.get
    first.mode shouldBe HarMode.Violent
    first.beliefs.surrounded shouldBe true
    val next = HarCore.step(first, HarRuntimeFrame.build(c, seen(Vector.empty), Vector.empty).copy(tick = 4)).toOption.get
    next.beliefs.surrounded shouldBe false
  }
  it should "recognize a gap within the segment even when the endpoint is on another walkable patch" in {
    val gap = topology(Vector(SpatialSurface("left", domain, ConvexArea.rectangle(0, 0, 1.25, 4)),
      SpatialSurface("right", domain, ConvexArea.rectangle(1.5, 0, 4, 4))))
    HarSurroundPolicy.observe(HarSurroundConfig(0.75), seen(Vector.empty), gap).blocked.map(_.direction) should contain(HarCardinal.East)
    an[IllegalArgumentException] should be thrownBy HarSurroundConfig(0)
  }
}
