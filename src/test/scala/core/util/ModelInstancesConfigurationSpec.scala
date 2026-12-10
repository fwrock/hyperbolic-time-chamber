package org.interscity.htc.core.util

import org.interscity.htc.core.util.scenario.{ScenarioConfiguration, ScenarioContracts}
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.api.{ApiConfigRegistry, SimulatorSettingsRegistry}
import org.interscity.htc.core.util.json.JsonUtil
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.databind.node.ObjectNode
import com.typesafe.config.ConfigFactory
import java.nio.file.{Files, Path}
import org.scalatest.BeforeAndAfterEach
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ModelInstancesConfigurationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterEach {
  private val mapper = new ObjectMapper()
  private val minimal = """{"format":"htc.simulation","scenario":{"name":"instances"},
    "clock":{"duration":100,"startRealTime":"2025-01-01T00:00:00.000"},"random":{"seed":42},
    "resources":{"actorsDataSources":[]},"models":[
      {"id":"transport","namespaces":["mobility"],"parameters":{"htc.mobility.meso.bicycle-speed-mps":7.5}},
      {"id":"society","namespaces":["civil"],"parameters":{"htc.civil.enabled":true}},
      {"id":"interaction","namespaces":["civil-mobility"],"bindings":{"mobility":"transport","civil":"society"}}
    ]}"""
  override def afterEach(): Unit = {
    SimulatorSettingsRegistry.clearAll(); SimulatorSettingsRegistry.installScenario(ConfigFactory.empty()); ApiConfigRegistry.clear()
  }
  private def models(json: String): String = {
    val n = mapper.readTree(minimal).asInstanceOf[ObjectNode]
    n.set[JsonNode]("models", mapper.readTree(json)); n.toString
  }
  "Model instances" should "preserve ids, namespace arrays and coupling bindings through normalization and serialization" in {
    val sim = ScenarioConfiguration.decode(minimal)
    sim.modelInstances.map(_.id) shouldBe Vector("transport","society","interaction")
    val defs = ModelBindings.active.changeModels(sim)
    defs.last.bindings shouldBe Map("mobility" -> "transport", "civil" -> "society")
    defs(1).entities.keySet should contain("civil.actor.CivilEnvironment")
    val received = JsonUtil.fromJson[org.interscity.htc.core.entity.configuration.Simulation](JsonUtil.toJson(sim))
    ModelBindings.active.changeModels(received) shouldBe defs
    SimulationUtil.installLocalScenarioSettings(received)
    SimulatorSettingsRegistry.effective.getDouble("htc.mobility.meso.bicycle-speed-mps") shouldBe 7.5
    SimulatorSettingsRegistry.effective.getBoolean("htc.civil.enabled") shouldBe true
  }
  it should "reject duplicate ids, unknown namespaces, missing bindings and unsupported repeated built-in instances" in {
    val invalid = List(
      """[{"id":"same","namespaces":["mobility"]},{"id":"same","namespaces":["civil"]}]""",
      """[{"id":"bad","namespaces":["unknown"]}]""",
      """[{"id":"bad","namespaces":[]}]""",
      """[{"id":"bad","namespaces":["civil","civil"]}]""",
      """[{"id":"bad","namespace":["civil"]}]""",
      """[{"id":"a","namespaces":["mobility"]},{"id":"b","namespaces":["mobility"]}]""",
      """[{"id":"bad","namespaces":["civil-mobility"]}]""",
      """[{"id":"bad","namespaces":["civil-mobility"],"bindings":{"civil":"missing","mobility":"missing"}}]"""
    )
    invalid.foreach(j => an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(models(j)))
  }
  it should "validate each instance's parameters against its namespace contract" in {
    for (p <- List("""{"typo":1}""", """{"htc.mobility.meso.bicycle-speed-mps":0}""",
      """{"htc.mobility.meso.bicycle-speed-mps":"7"}""", """{"htc.civil.enabled":true}""")) {
      an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(models(
        s"""[{"id":"transport","namespaces":["mobility"],"parameters":$p}]"""))
    }
  }
  it should "resolve external resources by the scenario directory without reading their contents during decoding" in {
    val root = mapper.readTree(minimal).asInstanceOf[ObjectNode]
    val resources = root.path("resources").asInstanceOf[ObjectNode]
    resources.set[JsonNode]("globalDataSources", mapper.readTree("""[{"id":"roads","loader":"road-network",
      "dataSource":{"sourceType":"json","info":{"path":"data/absent.json"}}}]"""))
    root.path("models").get(0).asInstanceOf[ObjectNode].set[JsonNode]("resources", mapper.readTree("""{"roadNetwork":"roads"}"""))
    val base = Path.of("/tmp/htc-instance-test")
    val sim = ScenarioConfiguration.decode(root.toString, Some(base))
    sim.cityMapFile shouldBe Some(base.resolve("data/absent.json").toString)
    val definitions = ModelBindings.active.changeModels(sim)
    definitions.head.resources("roadNetwork").path shouldBe sim.cityMapFile.get
    definitions.head.parameters should not include "absent.json"
    an[IllegalArgumentException] should be thrownBy ModelBindings.active.modelCatalog.load(definitions.head)
    an[IllegalArgumentException] should be thrownBy ScenarioConfiguration.decode(root.toString)
  }
  it should "retain plugin and mode-choice configuration under the mobility instance" in {
    val sim = ScenarioConfiguration.decode(models("""[{"id":"transport","namespaces":["mobility"],"parameters":{
      "modeChoice":{"enabled":true,"includedModes":["bicycle","walk"]},
      "plugins":{"emission":{"model":"vt_micro"}}}}]"""))
    sim.enableDynamicModeChoice shouldBe true
    sim.modeChoiceIncludedModes shouldBe Some(List("bicycle","walk"))
    sim.modelPlugins("emission")("model") shouldBe "vt_micro"
  }
  it should "preserve a composite instance with distinct property vocabularies" in {
    val sim = ScenarioConfiguration.decode(models("""[{"id":"urban","namespaces":["mobility","civil"]}]"""))
    ModelBindings.active.changeModels(sim).head.namespaces shouldBe Vector("mobility","civil")
  }
  it should "reject trailing JSON and validate the exported example" in {
    an[Exception] should be thrownBy ScenarioConfiguration.decode(minimal + " {}")
    val directory = Path.of("docs/examples/configuration/structured")
    val sim = ScenarioConfiguration.read(directory.resolve("simulation.json"))
    sim.modelInstances.head.id shouldBe "transport"
    Files.isRegularFile(Path.of(sim.cityMapFile.get)) shouldBe true
    mapper.readTree(Files.readString(directory.resolve("schemas/simulation.schema.json"))) shouldBe
      mapper.readTree(JsonUtil.toJson(ScenarioContracts.simulation))
  }
}
