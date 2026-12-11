package org.interscity.htc
package core.util.scenario

import core.entity.configuration.Simulation
import core.modelbinding.{GlobalResource, ModelBindings}
import core.util.SimulationClock
import core.util.json.JsonUtil

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.databind.node.ObjectNode

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Decodes the current release's public input into the engine's typed configuration. */
object ScenarioConfiguration {
  private val mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

  def read(path: Path): Simulation =
    decode(Files.readString(path), Some(path.toAbsolutePath.normalize().getParent))

  def decodeRequest(content: String): Simulation = {
    val request = mapper.readTree(content)
    require(request != null && request.isObject && request.path("simulation").isObject &&
      request.fieldNames().asScala.forall(Set("simulation", "executionSettings")), "expected a simulation configuration request")
    val execution = Option(request.get("executionSettings"))
    require(execution.forall(_.isObject), "executionSettings must be a document")
    decode(request.get("simulation").toString, executionSettings = execution)
  }

  def decode(content: String, directory: Option[Path] = None, executionSettings: Option[JsonNode] = None): Simulation = {
    val root = mapper.readTree(content)
    ScenarioContracts.validate(root, ScenarioContracts.simulation, "simulation")
    val bindings = ModelBindings.active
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
    flat.put("requiredModelNamespace", bindings.namespace)
    flat.set[JsonNode]("modelInstances", root.get("models"))
    flat.set[JsonNode]("settings", root.path("observations").path("parameters").deepCopy[JsonNode]())
    if (!flat.path("settings").isObject) flat.putObject("settings")
    val sources = root.path("resources").path("globalDataSources").elements().asScala.map { n =>
      val raw = n.path("dataSource").path("info").path("path").asText()
      require(directory.nonEmpty || Path.of(raw).isAbsolute, "Inline global resources require absolute paths")
      val path = directory.fold(Path.of(raw).normalize())(base => resolve(base, raw))
      GlobalResource(n.path("id").asText(), n.path("loader").asText(), n.path("dataSource").path("sourceType").asText(),
        path.toString, Option(n.get("sha256")).map(_.asText()))
    }.toVector
    flat.set[JsonNode]("globalDataSources", mapper.readTree(JsonUtil.toJson(sources)))

    var executionDirectory = directory
    require(executionSettings.isEmpty || root.has("executionSettingsFile"), "executionSettings requires executionSettingsFile")
    if (root.has("executionSettingsFile")) {
      val execution = executionSettings.getOrElse {
        require(directory.nonEmpty, "executionSettingsFile requires a file-based scenario or an executionSettings document")
        val path = resolve(directory.get, root.get("executionSettingsFile").asText())
        require(Files.isRegularFile(path), s"Execution settings file does not exist: $path")
        executionDirectory = Some(path.getParent)
        mapper.readTree(Files.readString(path))
      }
      ScenarioContracts.validate(execution, ScenarioContracts.execution, "executionSettings")
      val supplied = mapper.createObjectNode()
      List("synchronization", "reporters", "allocation", "execution").foreach { group =>
        execution.path(group).path("parameters").fields().asScala.foreach(e => supplied.set[JsonNode](e.getKey, e.getValue))
      }
      flat.set[JsonNode]("executionSettings", supplied)
      copy(execution.path("synchronization"), "timeManagerType", flat, "timeManagerType")
      copy(execution.path("execution"), "warmupTargets", flat, "warmupTargets")
      copy(execution.path("execution"), "calculationCache", flat, "calculationCache")
    }
    var decoded = JsonUtil.fromJson[Simulation](flat.toString)
    val catalog = bindings.modelCatalog
    val definitions = catalog.definitions(decoded)
    decoded = decoded.copy(settings = decoded.settings ++ catalog.initialSettings(definitions))
    bindings.modelModules.foreach { module =>
      decoded.modelInstances.filter(_.namespaces.contains(module.namespace)).foreach(i => decoded = module.configure(decoded, i))
    }
    require(decoded.endTick.forall(_ == Math.addExact(decoded.startTick, decoded.duration)),
      "clock.endTick must equal clock.startTick + clock.duration")
    ModelBindings.requireScenarioMatches(bindings.namespace, decoded.actorsDataSources.map(_.classType))
    SimulationClock.validateScenario(decoded, bindings)
    ScenarioSettings.read(decoded)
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
