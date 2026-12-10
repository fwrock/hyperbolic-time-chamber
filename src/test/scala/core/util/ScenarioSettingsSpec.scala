package org.interscity.htc
package core.util

import com.typesafe.config.ConfigFactory
import core.api.SimulatorSettingsRegistry
import core.entity.configuration.Simulation
import core.util.json.JsonUtil
import core.util.scenario.ScenarioSettingsExport
import java.time.LocalDateTime
import org.scalatest.BeforeAndAfterEach
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ScenarioSettingsSpec extends AnyFlatSpec with Matchers with BeforeAndAfterEach {
  private val registry = SimulatorSettingsRegistry
  private val scenario = Simulation(name = "config", description = "", startTick = 0L,
    startRealTime = LocalDateTime.of(2025, 1, 1, 0, 0), timeUnit = "seconds", timeStep = 1L, duration = 20L)
  override def beforeEach(): Unit = { registry.clearAll(); registry.installScenario(ConfigFactory.empty()) }
  override def afterEach(): Unit = beforeEach()
  private def install(settings: Map[String, Any] = Map.empty, execution: Map[String, Any] = Map.empty): Unit =
    SimulationUtil.installLocalScenarioSettings(scenario.copy(settings = settings, executionSettings = execution))

  "Normalized settings" should "retain JSON types and separate model and execution ownership" in {
    val normalized = scenario.copy(settings = Map("htc.routing.cache-strategy" -> "disabled", "htc.report-manager.enabled" -> false),
      executionSettings = Map("htc.warmup.max-workers-per-node" -> 3, "htc.routing.accounted.worker-ids" -> List(17,21)))
    SimulationUtil.installLocalScenarioSettings(JsonUtil.fromJson[Simulation](JsonUtil.toJson(normalized)))
    val effective = registry.effective
    effective.getString("htc.routing.cache-strategy") shouldBe "disabled"
    effective.getBoolean("htc.report-manager.enabled") shouldBe false
    effective.getInt("htc.warmup.max-workers-per-node") shouldBe 3
    effective.getLongList("htc.routing.accounted.worker-ids").size shouldBe 2
    registry.effectiveSource("htc.routing.cache-strategy") shouldBe "simulation_json"
  }
  it should "preserve defaults for omitted values" in {
    install()
    registry.effective.getString("htc.time-manager.conservative-transport") shouldBe
      ConfigFactory.load().getString("htc.time-manager.conservative-transport")
    registry.get("htc.simulation.duration") shouldBe Some("20")
  }
  it should "apply API over execution settings over deployment configuration" in {
    val base = ConfigFactory.parseString("htc.warmup.max-workers-per-node=8").withFallback(ConfigFactory.load())
    install(execution = Map("htc.warmup.max-workers-per-node" -> 3))
    registry.overlay(base).getInt("htc.warmup.max-workers-per-node") shouldBe 3
    registry.set("htc.warmup.max-workers-per-node", "5")
    registry.getInt("htc.warmup.max-workers-per-node", base) shouldBe 5
    registry.clear("htc.warmup.max-workers-per-node")
    registry.overlay(base).getInt("htc.warmup.max-workers-per-node") shouldBe 3
  }
  it should "replace rather than accumulate settings across scenarios and invalidate cached overlays" in {
    val base = ConfigFactory.load()
    install(execution = Map("htc.warmup.max-workers-per-node" -> 3))
    registry.overlay(base).getInt("htc.warmup.max-workers-per-node") shouldBe 3
    install()
    registry.overlay(base).getInt("htc.warmup.max-workers-per-node") shouldBe base.getInt("htc.warmup.max-workers-per-node")
  }
  it should "reject bad inputs and wrong ownership without changing the installed scenario" in {
    install(execution = Map("htc.warmup.max-workers-per-node" -> 3))
    val invalid = List(
      Map("htc.routing.cache-stratejy" -> "disabled"), Map("htc.unknown" -> Map.empty[String,Any]),
      Map("pekko.loglevel" -> "DEBUG"), Map("htc.report-manager.enabled" -> "maybe"),
      Map("htc.warmup.max-workers-per-node" -> 2), Map("htc.routing.cache-strategy" -> "bogus"),
      Map("htc.report-manager.enabled" -> null), Map("htc.simulation.duration" -> 21),
      Map("htc.simulation.config-file" -> "other.json"), Map("htc" -> Map("routing" -> Map("cache-strategy" -> "disabled"))))
    invalid.foreach { settings =>
      an[IllegalArgumentException] should be thrownBy install(settings)
      registry.effective.getInt("htc.warmup.max-workers-per-node") shouldBe 3
    }
    an[IllegalArgumentException] should be thrownBy install(execution = Map("htc.routing.accounted.worker-ids" -> 4))
  }
  it should "support execution settings previously backed only by reader defaults" in {
    install(execution = Map("htc.progressive-load.index-progress-log-step-pct" -> 5,
      "htc.time-manager.local-tick-progress-log-interval" -> 1000))
    registry.effective.getInt("htc.progressive-load.index-progress-log-step-pct") shouldBe 5
    registry.effective.getLong("htc.time-manager.local-tick-progress-log-interval") shouldBe 1000L
  }
  it should "export typed settings while redacting deployment secrets" in {
    registry.set("htc.report-manager.clickhouse.password", "not-for-export")
    install(execution = Map("htc.routing.accounted.worker-ids" -> List(17,21)))
    val json = JsonUtil.toJson(ScenarioSettingsExport.manifest(registry.effective))
    json should not include "not-for-export"
    json should include("<redacted>")
    json should include("[17,21]")
  }
  it should "use clock and resource fields instead of allowing duplicate parameter paths" in {
    an[IllegalArgumentException] should be thrownBy SimulationUtil.installLocalScenarioSettings(
      scenario.copy(cityMapFile = Some("a.json"), settings = Map("htc.mobility.city-map-file" -> "b.json")))
    an[IllegalArgumentException] should be thrownBy install(Map("htc.simulation.duration" -> 20))
    install()
    registry.effective.getDouble("htc.simulation.tick-duration-seconds") shouldBe 1.0
  }
}
