package org.interscity.htc.core.change

import java.nio.file.Files
import java.time.LocalDateTime
import org.interscity.htc.core.entity.configuration.Simulation
import org.interscity.htc.core.modelbinding.{GlobalResource, ModelCatalog, ModelInstance}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.configuration.BuiltinModelModules
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialResourceSessionSpec extends AnyFlatSpec with Matchers {
  private val definition = SpatialTopologyDefinition(1, "local-metric:resource-test", SpatialGrid(Point2(0, 0), 1),
    Vector(SpatialSurface("walkway", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(0, 0, 8, 3))))
  private val simulation = Simulation("walking", "", startTick = 0, duration = 10,
    startRealTime = LocalDateTime.of(2000, 1, 1, 0, 0), timeUnit = "seconds", timeStep = 1)

  "Spatial resource preparation" should "load through the mobility catalog and retain shared geometry after preparation" in {
    val file = Files.createTempFile("htc-spatial-topology-", ".json")
    Files.writeString(file, JsonUtil.toJson(definition))
    val bytesHash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
      .map(b => f"${b & 0xff}%02x").mkString
    val catalog = new ModelCatalog(BuiltinModelModules.forRuntime(_ => fail("spatial preparation invoked the road loader")))
    val resource = GlobalResource("walkway", SpatialTopologyResources.Loader, "json", file.toString, Some(bytesHash))
    val definitions = catalog.definitions(simulation.copy(globalDataSources = Vector(resource), modelInstances = Vector(
      ModelInstance("transport", Vector("mobility"), resources = Map(SpatialTopologyResources.Role -> "walkway")))))
    val session = new ChangeSession("spatial-resource-test", null, definitions)
    try {
      session.prepareResources(catalog)
      Files.delete(file)
      val config = SpatialLinkConfig("walkway", SpatialTopologyResources.sha256(definition))
      val first = SpatialTopologyResources.get(session, config)
      first.cells.size shouldBe 24
      (SpatialTopologyResources.get(session, config) eq first) shouldBe true
      an[IllegalArgumentException] should be thrownBy SpatialTopologyResources.get(session,
        config.copy(topologySha256 = "0" * 64))
    } finally { session.end(); Files.deleteIfExists(file) }
  }

  it should "reject a file hash mismatch before exposing a topology" in {
    val file = Files.createTempFile("htc-spatial-hash-", ".json")
    Files.writeString(file, JsonUtil.toJson(definition))
    val catalog = new ModelCatalog(BuiltinModelModules.forRuntime(_ => fail("unexpected road loader")))
    val definitions = catalog.definitions(simulation.copy(globalDataSources = Vector(
      GlobalResource("walkway", SpatialTopologyResources.Loader, "json", file.toString, Some("0" * 64))),
      modelInstances = Vector(ModelInstance("transport", Vector("mobility"), resources = Map("spatialTopology" -> "walkway")))))
    try {
      an[IllegalArgumentException] should be thrownBy catalog.load(definitions.head)
    } finally Files.deleteIfExists(file)
  }
}
