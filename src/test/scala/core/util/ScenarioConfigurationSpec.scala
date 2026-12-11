package org.interscity.htc
package core.util

import core.api.{ApiConfigRegistry, SimulatorSettingsRegistry}
import core.entity.configuration.Simulation

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.scenario.{ScenarioConfiguration, ScenarioContracts}
import org.scalatest.BeforeAndAfterEach
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

class ScenarioConfigurationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterEach {
  private val registry = SimulatorSettingsRegistry
  private val mapper = new com.fasterxml.jackson.databind.ObjectMapper()
  private val minimal = """{
    "format":"htc.simulation",
    "scenario":{"name":"grouped","description":"contract test"},
    "clock":{"duration":100,"startRealTime":"2025-01-01T00:00:00.000"},
    "random":{"seed":42},"resources":{"actorsDataSources":[]},
    "models":[{"id":"urban","namespaces":["mobility","civil"],"parameters":{"htc.mobility.meso.bicycle-speed-mps":7.5}}],
    "observations":{"parameters":{"htc.report-manager.kafka.micro-update-report-every":2}}
  }"""

  override def afterEach(): Unit = {
    registry.clearAll(); registry.installScenario(ConfigFactory.empty()); ApiConfigRegistry.clear()
  }
  override def beforeEach(): Unit = afterEach()

  private def changed(path: String, value: String): String = {
    val root = mapper.readTree(minimal).asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode]
    val parts = path.split('/')
    val parent = parts.dropRight(1).foldLeft(root: com.fasterxml.jackson.databind.JsonNode)((n,k) => if (n.isArray) n.get(k.toInt) else n.get(k))
      .asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode]
    parent.set[com.fasterxml.jackson.databind.JsonNode](parts.last, mapper.readTree(value))
    root.toString
  }

  "Structured scenario" should "decode groups to the existing runtime fields without publishing overrides" in {
    val sim = ScenarioConfiguration.decode(minimal)
    sim.name shouldBe "grouped"
    sim.duration shouldBe 100L
    sim.startTick shouldBe 0L
    sim.timeStep shouldBe 1L
    sim.tickDuration shouldBe Some(1.0)
    sim.randomSeed shouldBe Some(42L)
    sim.requiredModelNamespace shouldBe Some("hybrid")
    registry.get("htc.mobility.meso.bicycle-speed-mps") shouldBe None
    SimulationUtil.installLocalScenarioSettings(sim)
    registry.effective.getDouble("htc.mobility.meso.bicycle-speed-mps") shouldBe 7.5
    registry.effective.getInt("htc.report-manager.kafka.micro-update-report-every") shouldBe 2
    model.hybrid.util.MesoTrafficConfig.bicycleSpeedMps shouldBe 7.5
  }

  it should "load civil and mobility model parameters from the scenario without deployment declarations" in {
    val deployment = ConfigFactory.parseResources("application.conf").resolve()
    deployment.hasPath("htc.civil") shouldBe false
    deployment.hasPath("htc.mobility.meso") shouldBe false
    val sim = ScenarioConfiguration.decode(changed("models/0/parameters", """{
      "htc.civil.enabled":true,"htc.civil.destination-node-id":123,
      "htc.civil.evaluation-interval-ticks":17,"htc.mobility.meso.bicycle-speed-mps":6.5
    }"""))
    SimulationUtil.installLocalScenarioSettings(sim)
    val civil = model.civil.entity.state.CivilConfig.fromConfig(registry.effective)
    civil.enabled shouldBe true
    civil.destinationNodeId shouldBe Some(123L)
    civil.evaluationIntervalTicks shouldBe 17L
    model.hybrid.util.MesoTrafficConfig.bicycleSpeedMps shouldBe 6.5
    registry.effectiveSource("htc.civil.enabled") shouldBe "simulation_json"
  }

  it should "read the referenced execution file, resolve resource paths by their own document, and preserve provenance" in {
    val root = Files.createTempDirectory("htc-structured-config")
    Files.createDirectories(root.resolve("profiles"))
    Files.writeString(root.resolve("profiles/settings.json"), """{
      "format":"htc.simulation-settings",
      "synchronization":{"timeManagerType":"time-warp","parameters":{"htc.time-manager.total-instances":3}},
      "reporters":{"parameters":{"htc.report-manager.json.number-of-instances":2}},
      "execution":{"calculationCache":{"directory":"cache","entries":[]},"warmupTargets":[]}
    }""")
    val json = changed("resources", """{"globalDataSources":[{"id":"city","loader":"road-network",
      "dataSource":{"sourceType":"json","info":{"path":"data/city_map.json"}}}],"actorsDataSources":[{
      "id":"cars","classType":"hybrid.actor.Car","creationType":"LoadBalancedDistributed",
      "dataSource":{"sourceType":"json","info":{"path":"data/cars_0.json"}}}]}""")
    val tree = mapper.readTree(json).asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode]
    tree.put("executionSettingsFile", "profiles/settings.json")
    tree.path("models").get(0).asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode].putObject("resources").put("roadNetwork", "city")
    val input = root.resolve("simulation.json"); Files.writeString(input,tree.toString)
    val sim = SimulationUtil.loadSimulationConfig(input.toString)
    sim.timeManagerType shouldBe "time-warp"
    sim.cityMapFile shouldBe Some(root.resolve("data/city_map.json").toString)
    sim.actorsDataSources.head.dataSource.info("path") shouldBe root.resolve("data/cars_0.json").toString
    sim.calculationCache.get.directory shouldBe root.resolve("profiles/cache").toString
    SimulationUtil.installLocalScenarioSettings(sim)
    registry.effective.getInt("htc.time-manager.total-instances") shouldBe 3
    registry.effectiveSource("htc.time-manager.total-instances") shouldBe "simulation_settings_json"
    registry.effectiveSource("htc.mobility.meso.bicycle-speed-mps") shouldBe "simulation_json"
    val transmitted = JsonUtil.fromJson[Simulation](JsonUtil.toJson(sim))
    transmitted.executionSettings shouldBe sim.executionSettings
    transmitted.requiredModelNamespace shouldBe sim.requiredModelNamespace
  }

  it should "reject wrong ownership, unknown fields and invalid primitive types before changing global settings" in {
    val invalid = List(
      changed("models/0/parameters", """{"htc.time-manager.total-instances":4}"""),
      changed("models/0/parameters", """{"htc.report-manager.clickhouse.host":"elsewhere"}"""),
      changed("models/0/parameters", """{"htc.mobility.meso.bicycle-speed-mps":0}"""),
      changed("models/0/parameters", """{"htc.mobilty.meso.entry-density":"inclusive"}"""),
      changed("models/0/parameters", """{"htc.mobility.meso.entry-density":"invented"}"""),
      changed("models/0/parameters", """{"htc.mobility.meso.bicycle-speed-mps":"7.5"}"""),
      changed("clock", """{"duration":10,"startRealTime":"2025-01-01T00:00:00","duraton":20}"""),
      changed("clock/duration", "-1"), changed("random/seed", "null"),
      changed("clock/tickDuration", "0.3"), changed("models/0/namespaces", "[\"unknown\"]"),
      changed("format", "\"htc.simulation.v999\"")
    )
    invalid.foreach { json =>
      an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(json)
      registry.get("htc.simulation.duration") shouldBe None
    }
  }

  it should "reject duplicate JSON fields and formats mixed with legacy fields" in {
    an[Exception] should be thrownBy ScenarioConfiguration.decode(minimal.replace("\"duration\":100", "\"duration\":100,\"duration\":200"))
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(minimal.dropRight(1) + ",\"duration\":200}")
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(minimal.replace("\"format\":\"htc.simulation\",", ""))
  }

  it should "reject absent execution files and ambiguous inline references" in {
    val referenced = minimal.dropRight(1) + ",\"executionSettingsFile\":\"missing.json\"}"
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(referenced)
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(referenced,Some(Files.createTempDirectory("htc-no-settings")))
  }

  it should "reject model and infrastructure parameters in the execution contract" in {
    val cases = List(
      """{"format":"htc.simulation-settings","synchronization":{"parameters":{"htc.mobility.meso.bicycle-speed-mps":6}}}""",
      """{"format":"htc.simulation-settings","reporters":{"parameters":{"htc.report-manager.clickhouse.password":"secret"}}}""",
      """{"format":"htc.simulation-settings","synchronization":{"parameters":{"htc.time-manager.total-instances":1.5}}}""",
      """{"format":"htc.simulation-settings","reporters":{"parameters":{"htc.time-manager.total-instances":2}}}"""
    )
    cases.foreach { content =>
      an[IllegalArgumentException] should be thrownBy ScenarioContracts.validate(mapper.readTree(content),ScenarioContracts.execution,"settings")
    }
  }

  it should "use declared model defaults instead of deployment values and preserve omitted operational defaults" in {
    val sim = ScenarioConfiguration.decode(changed("models/0/parameters","{}"))
    SimulationUtil.installLocalScenarioSettings(sim)
    val deployment = ConfigFactory.parseString("htc.mobility.meso.bicycle-speed-mps=22\nhtc.time-manager.total-instances=9")
      .withFallback(ConfigFactory.load())
    registry.overlay(deployment).getDouble("htc.mobility.meso.bicycle-speed-mps") shouldBe 5.56
    registry.overlay(deployment).getInt("htc.time-manager.total-instances") shouldBe 9
    registry.overlay(ConfigFactory.parseString("htc.civil.environment-id=77").withFallback(deployment))
      .hasPath("htc.civil.environment-id") shouldBe false
  }

  it should "replace scenario-owned defaults and make vehicle policy readers observe the next prepared scenario" in {
    SimulationUtil.installLocalScenarioSettings(ScenarioConfiguration.decode(changed("models/0/parameters",
      """{"htc.meso.immediate-node-transfer":false,"htc.meso.carry-rounding":false}""")))
    model.hybrid.util.VehicleSimulationConfig.mesoImmediateNodeTransfer shouldBe false
    model.mobility.util.VehicleSimulationConfig.mesoCarryRounding shouldBe false
    SimulationUtil.installLocalScenarioSettings(ScenarioConfiguration.decode(changed("models/0/parameters","{}")))
    model.hybrid.util.VehicleSimulationConfig.mesoImmediateNodeTransfer shouldBe true
    model.mobility.util.VehicleSimulationConfig.mesoCarryRounding shouldBe true
  }

  it should "reject a normalized scenario prepared for another runtime adapter" in {
    val sim = ScenarioConfiguration.decode(minimal).copy(requiredModelNamespace = Some("mobility"))
    an[IllegalArgumentException] should be thrownBy SimulationUtil.installLocalScenarioSettings(sim)
    registry.get("htc.simulation.duration") shouldBe None
  }

  it should "support nullable model inputs without inheriting a deployment's actor reference" in {
    val sim = ScenarioConfiguration.decode(changed("models/0/parameters",
      """{"htc.civil.environment-id":77,"htc.civil.epstein.hardship":0.5}"""))
    SimulationUtil.installLocalScenarioSettings(sim)
    registry.effective.getLong("htc.civil.environment-id") shouldBe 77L
    registry.effective.getDouble("htc.civil.epstein.hardship") shouldBe 0.5
    SimulationUtil.installLocalScenarioSettings(ScenarioConfiguration.decode(changed("models/0/parameters",
      """{"htc.civil.environment-id":null}""")))
    registry.effective.hasPath("htc.civil.environment-id") shouldBe false
  }

  it should "revalidate normalized inputs received from another JVM before installing them" in {
    val s = ScenarioConfiguration.decode(minimal)
    an[IllegalArgumentException] should be thrownBy SimulationUtil.installLocalScenarioSettings(
      s.copy(settings=Map("htc.mobility.meso.bicycle-speed-mps" -> "not-a-number")))
    registry.get("htc.simulation.duration") shouldBe None
  }

  it should "publish the same contracts used by the decoder alongside the runnable example" in {
    val directory = Path.of("docs/examples/configuration/structured/schemas")
    mapper.readTree(Files.readString(directory.resolve("simulation.schema.json"))) shouldBe
      mapper.readTree(JsonUtil.toJson(ScenarioContracts.simulation))
    mapper.readTree(Files.readString(directory.resolve("simulation.settings.schema.json"))) shouldBe
      mapper.readTree(JsonUtil.toJson(ScenarioContracts.execution))
    val example = ScenarioConfiguration.read(directory.getParent.resolve("simulation.json"))
    example.executionSettings("htc.time-manager.total-instances") shouldBe 2L
    example.actorsDataSources.foreach(s => Files.isRegularFile(Path.of(s.dataSource.info("path").toString)) shouldBe true)
  }

  it should "prepare the same current documents received together over HTTP" in {
    val root = mapper.readTree(minimal).asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode]
    root.put("executionSettingsFile", "simulation.settings.json")
    val request = mapper.createObjectNode()
    request.set[com.fasterxml.jackson.databind.JsonNode]("simulation", root)
    request.set[com.fasterxml.jackson.databind.JsonNode]("executionSettings", mapper.readTree("""{
      "format":"htc.simulation-settings", "synchronization":{"parameters":{"htc.time-manager.total-instances":3}}
    }"""))
    val simulation = ScenarioConfiguration.decodeRequest(request.toString)
    simulation.modelInstances.head.id shouldBe "urban"
    simulation.executionSettings("htc.time-manager.total-instances") shouldBe 3L
    request.put("extra",true)
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decodeRequest(request.toString)
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decodeRequest(minimal)
  }

  it should "reject previous input layouts instead of maintaining compatibility readers" in {
    val flat = """{"name":"old","description":"d","startTick":0,"duration":10,"timeUnit":"seconds","timeStep":1,
      "startRealTime":"2025-01-01T00:00:00.000","cityMapFile":"city.json"}"""
    val oldModels = changed("models", """{"namespace":"hybrid","parameters":{}}""")
    for (json <- List(flat, s"""{"simulation":$flat}""", oldModels)) {
      an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(json)
    }
  }
}
