package org.interscity.htc
package core.util.scenario

import core.entity.configuration.Simulation
import core.util.SimulationClock

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import org.interscity.htc.core.util.json.JsonUtil

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Converts the versioned public documents to the engine's established typed configuration. */
object ScenarioConfiguration {
  private val mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)

  def read(path: Path): Simulation =
    decode(Files.readString(path), Some(path.toAbsolutePath.normalize().getParent))

  def decode(content: String, directory: Option[Path] = None): Simulation = {
    val parsed = mapper.readTree(content)
    require(parsed != null && parsed.isObject, "simulation configuration must be an object")
    val root = if (parsed.has("simulation")) parsed.get("simulation") else parsed
    require(root != null && root.isObject, "simulation must be an object")
    if (root.has("format")) {
      require(root.path("format").asText() == ScenarioContracts.SimulationFormat, "Unsupported simulation format")
      structured(root, directory)
    } else {
      require(!root.has("scenario") && !root.has("clock") && !root.has("models"),
        s"Grouped configuration requires format=${ScenarioContracts.SimulationFormat}")
      JsonUtil.fromJson[Simulation](root.toString)
    }
  }

  private def structured(root: JsonNode, directory: Option[Path]): Simulation = {
    ScenarioContracts.validate(root, ScenarioContracts.simulation, "simulation")
    val flat = mapper.createObjectNode()
    List("scenario", "clock", "resources", "population").foreach { group =>
      root.path(group).fields().asScala.foreach(e => flat.set[JsonNode](e.getKey, e.getValue))
    }
    if (!flat.has("description")) flat.put("description", "")
    if (!flat.has("startTick")) flat.put("startTick", 0L)
    if (!flat.has("timeUnit")) flat.put("timeUnit", "seconds")
    if (!flat.has("timeStep")) flat.put("timeStep", 1L)
    if (!flat.has("tickDuration")) flat.put("tickDuration", 1.0)
    flat.set[JsonNode]("randomSeed", root.path("random").get("seed"))
    flat.put("configurationFormat", ScenarioContracts.SimulationFormat)
    flat.set[JsonNode]("requiredModelNamespace", root.path("models").get("namespace"))
    copy(root.path("models"), "plugins", flat, "modelPlugins")
    val modeChoice = root.path("models").path("modeChoice")
    copy(modeChoice, "enabled", flat, "enableDynamicModeChoice")
    copy(modeChoice, "includedModes", flat, "modeChoiceIncludedModes")
    val parameters = mapper.createObjectNode()
    List("models", "observations").foreach { group =>
      root.path(group).path("parameters").fields().asScala.foreach(e => parameters.set[JsonNode](e.getKey, e.getValue))
    }
    flat.set[JsonNode]("settings", parameters)

    var executionDirectory = directory
    if (root.has("executionSettingsFile")) {
      require(directory.nonEmpty, "executionSettingsFile requires a file-based scenario; inline configuration has no scenario directory")
      val path = resolve(directory.get, root.get("executionSettingsFile").asText())
      require(Files.isRegularFile(path), s"Execution settings file does not exist: $path")
      val execution = mapper.readTree(Files.readString(path))
      ScenarioContracts.validate(execution, ScenarioContracts.execution, "executionSettings")
      executionDirectory = Some(path.getParent)
      val supplied = mapper.createObjectNode()
      List("synchronization", "reporters", "allocation", "execution").foreach { group =>
        execution.path(group).path("parameters").fields().asScala.foreach(e => supplied.set[JsonNode](e.getKey, e.getValue))
      }
      flat.set[JsonNode]("executionSettings", supplied)
      copy(execution.path("synchronization"), "timeManagerType", flat, "timeManagerType")
      copy(execution.path("execution"), "warmupTargets", flat, "warmupTargets")
      copy(execution.path("execution"), "calculationCache", flat, "calculationCache")
    }
    val decoded = JsonUtil.fromJson[Simulation](flat.toString)
    require(decoded.endTick.forall(_ == Math.addExact(decoded.startTick, decoded.duration)),
      "clock.endTick must equal clock.startTick + clock.duration")
    SimulationClock.validateScenario(decoded, core.modelbinding.ModelBindings.forNamespace(decoded.requiredModelNamespace.get))
    // Validate ownership and JSON/HOCON values before any global layer can be installed.
    ScenarioSettings.read(decoded, Map.empty)
    directory.fold(decoded) { base =>
      decoded.copy(
        cityMapFile = decoded.cityMapFile.map(p => resolve(base, p).toString),
        transitMapFile = decoded.transitMapFile.map(p => resolve(base, p).toString),
        transitRoutesFile = decoded.transitRoutesFile.map(p => resolve(base, p).toString),
        actorsDataSources = decoded.actorsDataSources.map { source =>
          val path = source.dataSource.info("path").asInstanceOf[String]
          source.copy(dataSource = source.dataSource.copy(info = source.dataSource.info.updated("path", resolve(base, path).toString)))
        },
        partial = decoded.partial.map(p => p.copy(selectionFile = resolve(base, p.selectionFile).toString,
          reportFile = p.reportFile.map(f => resolve(base, f).toString))),
        modifications = decoded.modifications.map(m => m.copy(files = m.files.map(p => resolve(base, p).toString))),
        executionSettings = decoded.executionSettings.map {
          case (key, value: String) if key.endsWith(".directory") => key -> resolve(executionDirectory.getOrElse(base), value).toString
          case entry => entry
        },
        calculationCache = decoded.calculationCache.map(c => c.copy(directory = resolve(executionDirectory.getOrElse(base), c.directory).toString)))
    }
  }

  private def copy(from: JsonNode, name: String, to: ObjectNode, target: String): Unit =
    if (from.has(name)) to.set[JsonNode](target, from.get(name))

  private def resolve(base: Path, value: String): Path = base.resolve(value).toAbsolutePath.normalize()
}
