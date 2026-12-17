package org.interscity.htc.model.spatial

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialPerceptionSpec extends AnyFlatSpec with Matchers {
  private val topology = SpatialTestNetwork.topology
  private val config = SpatialLinkConfig("vision", SpatialTopologyResources.sha256(topology.definition))
  private val simple = SpatialTestNetwork.rectangle(0, 0, 8, 3)
  private val simpleConfig = SpatialLinkConfig("vision", SpatialTopologyResources.sha256(simple.definition))
  private val domain = SpatialDomainRef(SpatialDomainKind.Link, 1)
  private def person(id: Long, x: Double, y: Double = 0.5) = SpatialTestNetwork.person(id, x, y)
  private def state(values: Vector[SpatialPlacement], tick: Long = 2): SpatialLinkState = {
    val records = values.map { p =>
      val route = SpatialWalkRoute(1, Vector(p.footprint.pose.position), 1, holdAtDestination = true)
      SpatialWalkRecord(p.entity, 1, p.entity.classType, Some(BeginSpatialWalk(1, 10, 20, route)),
        SpatialWalkStatus.Holding, Some(p), nextPoint = 0)
    }
    SpatialLinkState(simpleConfig, snapshot = SpatialSnapshot(tick = tick, placements = values), records = records)
  }
  private def request(id: Long = 1, tick: Long = 2, range: Double = 3) =
    SpatialDomainObservationRequest(id, tick, person(1, 0.5).entity, Point2(0.5, 0.5), range, 100, simpleConfig.topologySha256)

  "Spatial perception" should "exclude the observer and apply metric range independently of node identifiers" in {
    val vision = SpatialVisionConfig(simpleConfig, rangeMeters = 3)
    val pending = SpatialPerception.prepare(1, 3, person(1, 0.5).entity, Point2(0.5, 0.5), vision, simple).toOption.get
    val reply = SpatialPerception.domainReply(Some(state(Vector(person(1, 0.5), person(2, 3.5), person(3, 5.5)))), domain,
      request(), 10, 3)
    val observed = SpatialPerception.finish(pending.copy(replies = Vector(reply)), simple)
    observed.status shouldBe SpatialObservationStatus.Complete
    observed.asOfTick shouldBe 2L
    observed.visible.map(_.entity.id) shouldBe Vector(2L)
  }

  it should "return the same previous-tick frame before and after the domain advances" in {
    val old = state(Vector(person(1, 0.5), person(2, 2.5)))
    val before = SpatialPerception.domainReply(Some(old), domain, request(), 10, 3)
    val checkpoint = SpatialPerception.checkpoint(old, 3)
    val moved = state(Vector(person(1, 0.5), person(2, 6.5)), tick = 3)
      .copy(perceptionHistory = checkpoint.perceptionHistory)
    SpatialPerception.domainReply(Some(moved), domain, request(), 10, 3) shouldBe before
    val restored = JsonUtil.fromJson[SpatialLinkState](JsonUtil.toJson(moved))
    SpatialPerception.domainReply(Some(restored), domain, request(), 10, 3) shouldBe before
  }

  it should "cover idle intervals but refuse future or discarded history" in {
    val old = state(Vector(person(1, 0.5)))
    SpatialPerception.domainReply(Some(old), domain, request(tick = 19), 1, 20).status shouldBe SpatialObservationStatus.Complete
    SpatialPerception.domainReply(Some(old), domain, request(tick = 20), 1, 20).status shouldBe SpatialObservationStatus.HistoryUnavailable
    SpatialPerception.domainReply(Some(old), domain, request(tick = 0), 1, 20).status shouldBe SpatialObservationStatus.HistoryUnavailable
    val next = SpatialPerception.checkpoint(old, 20)
    next.perceptionHistory.head.fromTick shouldBe 2L
    next.perceptionHistory.head.untilTick shouldBe 19L
  }

  it should "make missing and over-budget domains unavailable rather than an empty successful observation" in {
    SpatialPerception.domainReply(None, domain, request(), 1, 3).status shouldBe SpatialObservationStatus.Disabled
    val occupied = state(Vector(person(1, 0.5), person(2, 1.5)))
    SpatialPerception.domainReply(Some(occupied), domain, request().copy(maxEntities = 1), 1, 3)
      .status shouldBe SpatialObservationStatus.BudgetExceeded
    SpatialPerception.domainReply(Some(occupied), domain, request().copy(topologySha256 = "0" * 64), 1, 3)
      .status shouldBe SpatialObservationStatus.Inconsistent
    SpatialPerception.prepare(1, 3, person(1, 0.5).entity, Point2(0.5, 0.5),
      SpatialVisionConfig(simpleConfig, rangeMeters = 10, maxCells = 1), simple) shouldBe Left(SpatialObservationStatus.BudgetExceeded)
  }

  it should "reject a moved observer and duplicated occupants across domains" in {
    val pending = SpatialPerception.prepare(1, 3, person(1, 0.5).entity, Point2(0.5, 0.5), SpatialVisionConfig(simpleConfig), simple).toOption.get
    val reply = SpatialDomainObservationReply(1, 1, domain, 2, SpatialObservationStatus.Complete, Vector(person(1, 1.5)))
    SpatialPerception.finish(pending.copy(replies = Vector(reply)), simple).status shouldBe SpatialObservationStatus.InvalidObserver
    SpatialPerception.finish(pending.copy(replies = Vector(reply.copy(placements = Vector(person(1, 0.5), person(1, 0.5))))), simple)
      .status shouldBe SpatialObservationStatus.Inconsistent
  }

  it should "require every requested domain and one common timestamp regardless of response order" in {
    val cells = topology.cells.values.toVector
    val origin = topology.grid.center(cells.head.id)
    val observer = SpatialEntityRef("person", 1)
    val pending = SpatialPerception.prepare(1, 3, observer, origin, SpatialVisionConfig(config, rangeMeters = 100), topology).toOption.get
    val replies = pending.domains.map(d => SpatialDomainObservationReply(1, 1, d, 2, SpatialObservationStatus.Complete,
      if (d == pending.originDomain) Vector(SpatialPlacement(observer, PedestrianFootprint(Pose2(origin)))) else Vector.empty))
    SpatialPerception.finish(pending.copy(replies = replies), topology) shouldBe
      SpatialPerception.finish(pending.copy(replies = replies.reverse), topology)
    SpatialPerception.finish(pending.copy(replies = replies.tail), topology).status shouldBe SpatialObservationStatus.Inconsistent
    SpatialPerception.finish(pending.copy(replies = replies.updated(0, replies.head.copy(asOfTick = 1))), topology)
      .status shouldBe SpatialObservationStatus.Inconsistent
  }

  it should "apply exact visibility to connected candidates around a corner" in {
    val corner = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:corner", SpatialGrid(Point2(0, 0), 1),
      Vector(SpatialSurface("horizontal", domain, ConvexArea.rectangle(0, 0, 6, 2)),
        SpatialSurface("vertical", domain, ConvexArea.rectangle(4, 0, 6, 6)))))
    val c = SpatialLinkConfig("corner", SpatialTopologyResources.sha256(corner.definition))
    val pending = SpatialPerception.prepare(1, 3, person(1, 0.5).entity, Point2(0.5, 0.5), SpatialVisionConfig(c, 10), corner).toOption.get
    val reply = SpatialDomainObservationReply(1, 1, domain, 2, SpatialObservationStatus.Complete,
      Vector(person(1, 0.5), person(2, 5.5), person(3, 5.5, 5.5)))
    SpatialPerception.finish(pending.copy(replies = Vector(reply)), corner).visible.map(_.entity.id) shouldBe Vector(2L)
  }
}
