package org.interscity.htc.model.civil

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilSpatialWalking
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilSpatialWalkingSpec extends AnyFlatSpec with Matchers {
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:civil-route",
    SpatialGrid(Point2(0, 0), 1), Vector(
      SpatialSurface("home", SpatialDomainRef(SpatialDomainKind.Node, 10), ConvexArea.rectangle(0, 0, 2, 3)),
      SpatialSurface("road", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(2, 0, 6, 3)),
      SpatialSurface("site", SpatialDomainRef(SpatialDomainKind.Node, 20), ConvexArea.rectangle(6, 0, 8, 3)))))
  private val config = CivilSpatialConfig(SpatialLinkConfig("civilroute", SpatialTopologyResources.sha256(topology.definition)),
    linkAliases = Vector(CivilSpatialLinkAlias(2, 1)))

  "Civil spatial routing" should "refine a native route through its endpoint nodes and compress straight cells" in {
    val route = CivilSpatialWalking.route(topology, config, 10, 20, Vector(1L -> 20L), None, true).get
    route.sections.map(_.domain) shouldBe Vector(SpatialDomainRef(SpatialDomainKind.Node, 10),
      SpatialDomainRef(SpatialDomainKind.Link, 1), SpatialDomainRef(SpatialDomainKind.Node, 20))
    route.sections.last.points shouldBe Vector(Point2(6.5, 0.5))
    route.sections.map(_.points.size).sum shouldBe 5
    route.holdAtDestination shouldBe true
    SpatialWalkGeometry.valid(topology, BeginSpatialWalk(1, 10, 20, route), SpatialEntityRef("person", 1)) shouldBe true
  }

  it should "return from the held metric location using an explicit reverse-link alias" in {
    val route = CivilSpatialWalking.route(topology, config, 20, 10, Vector(2L -> 10L), Some(Point2(6.5, 0.5)), false).get
    route.firstDomain shouldBe SpatialDomainRef(SpatialDomainKind.Node, 20)
    route.points.head shouldBe Point2(6.5, 0.5)
    route.sections(1).domain.id shouldBe 1L
    route.holdAtDestination shouldBe false
  }

  it should "support local participation without inventing distance or a link" in {
    val route = CivilSpatialWalking.route(topology, config, 10, 10, Vector.empty, None, true).get
    route.sections.size shouldBe 1
    route.points shouldBe Vector(Point2(0.5, 0.5))
  }

  it should "connect a metric position inside a cell to its centre before following the grid path" in {
    val start = Point2(7.2, 1.2)
    val route = CivilSpatialWalking.route(topology, config, 20, 10, Vector(2L -> 10L), Some(start), false).get
    route.points.head shouldBe start
    route.points(1) shouldBe topology.grid.center(topology.cellAt(start).get.id)
    SpatialWalkGeometry.valid(topology, BeginSpatialWalk(1, 20, 10, route), SpatialEntityRef("person", 1)) shouldBe true
  }

  it should "reject unmapped domains, wrong origins and exhausted searches instead of falling back to a timer" in {
    CivilSpatialWalking.route(topology, config, 10, 20, Vector(999L -> 20L), None, true) shouldBe None
    CivilSpatialWalking.route(topology, config, 10, 20, Vector(1L -> 20L), Some(Point2(4.5, 0.5)), true) shouldBe None
    CivilSpatialWalking.route(topology, config.copy(maxSearchCells = 1), 10, 20, Vector(1L -> 20L), None, true) shouldBe None
    CivilSpatialWalking.route(topology, config, 10, 20, Vector.empty, None, true) shouldBe None
  }
}
