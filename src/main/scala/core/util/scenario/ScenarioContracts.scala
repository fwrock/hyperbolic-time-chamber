package org.interscity.htc
package core.util.scenario

import com.fasterxml.jackson.databind.JsonNode
import org.interscity.htc.core.util.json.JsonUtil

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** Published schemas and the bounded vocabulary used to validate these two input contracts. */
object ScenarioContracts {
  val SimulationFormat = "htc.simulation"
  val ExecutionFormat = "htc.simulation-settings"
  private def obj(properties: Map[String, Any], required: List[String] = Nil): Map[String, Any] =
    Map("type" -> "object", "properties" -> properties, "required" -> required, "additionalProperties" -> false)
  private def string = Map[String, Any]("type" -> "string", "minLength" -> 1)
  private def strings = Map[String, Any]("type" -> "array", "items" -> string)
  private def integer = Map[String, Any]("type" -> "integer", "minimum" -> 0)
  private def boolean = Map[String, Any]("type" -> "boolean")
  private def parameters(scope: SettingOwnership.Scope, group: Option[String] = None): Map[String, Any] =
    obj(SettingOwnership.keys.filter(k => SettingOwnership.scope(k) == scope &&
      group.forall(_ == SettingOwnership.executionGroup(k))).map(k => k -> SettingOwnership.property(k)).toMap)
  private def document(id: String, schema: Map[String, Any]): Map[String, Any] = schema ++ Map(
    "$schema" -> "https://json-schema.org/draft/2020-12/schema", "$id" -> id,
    "x-htc-apply-phase" -> "preparation", "x-htc-runtime-editable" -> false)

  private val dataSource = obj(Map(
    "sourceType" -> Map("type" -> "string", "enum" -> List("json", "sqlite")),
    "info" -> Map("type" -> "object", "properties" -> Map("path" -> string), "required" -> List("path"))),
    List("sourceType", "info"))
  private val actorSource = obj(Map("id" -> string, "classType" -> string,
    "creationType" -> Map("type" -> "string", "enum" -> core.enumeration.CreationTypeEnum.values.map(_.toString).toList),
    "loadingStrategy" -> Map("type" -> "string", "enum" -> List("EAGER", "PROGRESSIVE")),
    "entityLifecycle" -> Map("type" -> "string", "enum" -> List("STATIC", "DYNAMIC")),
    "dataSource" -> dataSource), List("id", "classType", "dataSource"))

  val simulation: Map[String, Any] = document("htc:configuration/simulation", obj(Map(
    "$schema" -> string, "format" -> Map("const" -> SimulationFormat),
    "scenario" -> obj(Map("id" -> string, "name" -> string, "description" -> Map("type" -> "string")), List("name")),
    "clock" -> obj(Map("startTick" -> integer, "endTick" -> integer, "duration" -> integer,
      "startRealTime" -> (string + ("pattern" -> "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?$")),
      "timeUnit" -> Map("const" -> "seconds"), "timeStep" -> Map("const" -> 1),
      "tickDuration" -> Map("type" -> "number", "exclusiveMinimum" -> 0, "maximum" -> 1),
      "extendSimulationIfPendingEventsAfterEnd" -> boolean), List("duration", "startRealTime")),
    "random" -> obj(Map("seed" -> Map("type" -> "integer")), List("seed")),
    "resources" -> obj(Map("transitMapFile" -> string, "transitRoutesFile" -> string,
      "globalDataSources" -> Map("type" -> "array", "items" -> obj(Map(
        "id" -> string, "loader" -> string, "sha256" -> (string + ("pattern" -> "^[a-fA-F0-9]{64}$")),
        "dataSource" -> dataSource), List("id", "loader", "dataSource"))),
      "actorsDataSources" -> Map("type" -> "array", "items" -> actorSource),
      "postLoadRegistrationClasses" -> strings, "dynamicActorTypes" -> strings), List("actorsDataSources")),
    "population" -> obj(Map(
      "partial" -> obj(Map("selectionFile" -> string, "filterableClasses" -> strings, "reportFile" -> string), List("selectionFile")),
      "modifications" -> obj(Map("files" -> strings)),
      "loadFilter" -> obj(Map("includeClasses" -> strings, "excludeClasses" -> strings, "transforms" -> strings)))),
    "models" -> Map("type" -> "array", "minItems" -> 1, "items" -> obj(Map(
      "id" -> string,
      "namespaces" -> Map("type" -> "array", "minItems" -> 1, "uniqueItems" -> true, "items" -> string),
      "parameters" -> Map("type" -> "object"),
      "resources" -> Map("type" -> "object", "additionalProperties" -> string),
      "bindings" -> Map("type" -> "object", "additionalProperties" -> string)), List("id", "namespaces"))),
    "observations" -> obj(Map("parameters" -> parameters(SettingOwnership.Scope.Observation))),
    "executionSettingsFile" -> string
  ), List("format", "scenario", "clock", "random", "resources", "models")))

  val execution: Map[String, Any] = document("htc:configuration/simulation-settings", obj(Map(
    "$schema" -> string, "format" -> Map("const" -> ExecutionFormat),
    "synchronization" -> obj(Map("timeManagerType" -> Map("type" -> "string", "enum" ->
      List(core.enumeration.TimeManagerTypeEnum.DISCRETE_EVENT, core.enumeration.TimeManagerTypeEnum.TIME_WARP)),
      "parameters" -> parameters(SettingOwnership.Scope.Execution, Some("synchronization")))),
    "reporters" -> obj(Map("parameters" -> parameters(SettingOwnership.Scope.Execution, Some("reporters")))),
    "allocation" -> obj(Map("parameters" -> parameters(SettingOwnership.Scope.Execution, Some("allocation")))),
    "execution" -> obj(Map("parameters" -> parameters(SettingOwnership.Scope.Execution, Some("execution")),
      "warmupTargets" -> strings,
      "calculationCache" -> obj(Map("directory" -> string, "entries" -> strings, "refresh" -> boolean))))
  ), List("format")))

  def validateParameter(key: String, value: Any): Unit =
    validate(tree(value), SettingOwnership.property(key), key)

  def validate(node: JsonNode, schema: Map[String, Any], path: String): Unit = {
    require(node != null, s"$path is missing")
    schema.get("const").foreach { v =>
      val expected = tree(v)
      require(node == expected || (node.isNumber && expected.isNumber && node.decimalValue().compareTo(expected.decimalValue()) == 0),
        s"$path must be $v")
    }
    schema.get("enum").foreach(v => require(tree(v).elements().asScala.exists(_ == node), s"Invalid value for $path"))
    schema.get("type").foreach { t =>
      def matches(kind: String): Boolean = kind match {
        case "null" => node.isNull
        case "object" => node.isObject
        case "array" => node.isArray
        case "string" => node.isTextual
        case "boolean" => node.isBoolean
        case "integer" => node.isIntegralNumber || (node.isNumber && node.asDouble().isFinite && node.asDouble() == math.rint(node.asDouble()))
        case "number" => node.isNumber && node.asDouble().isFinite
        case _ => false
      }
      val valid = t match {
        case types: List[?] => types.exists(k => matches(k.toString))
        case kind => matches(kind.toString)
      }
      require(valid, s"$path expects $t")
    }
    if (node.isObject) {
      val properties = schema.getOrElse("properties", Map.empty).asInstanceOf[Map[String, Any]]
      schema.getOrElse("required", Nil).asInstanceOf[List[String]].foreach(k => require(node.has(k), s"$path.$k is required"))
      node.fields().asScala.foreach { e =>
        properties.get(e.getKey) match {
          case Some(s: Map[?, ?]) => validate(e.getValue, s.asInstanceOf[Map[String, Any]], s"$path.${e.getKey}")
          case _ => schema.get("additionalProperties") match {
            case Some(false) => throw new IllegalArgumentException(s"Unknown field $path.${e.getKey}")
            case Some(s: Map[?, ?]) => validate(e.getValue, s.asInstanceOf[Map[String, Any]], s"$path.${e.getKey}")
            case _ => ()
          }
        }
      }
    }
    if (node.isArray) {
      schema.get("minItems").foreach(v => require(node.size() >= v.asInstanceOf[Int], s"$path needs at least $v items"))
      if (schema.get("uniqueItems").contains(true))
        require(node.elements().asScala.toVector.distinct.size == node.size(), s"$path has duplicate items")
      schema.get("items").foreach { s =>
        node.elements().asScala.zipWithIndex.foreach((n, i) => validate(n, s.asInstanceOf[Map[String, Any]], s"$path[$i]"))
      }
    }
    if (node.isTextual) {
      schema.get("minLength").foreach(v => require(node.asText().length >= v.asInstanceOf[Int], s"$path is empty"))
      schema.get("pattern").foreach(v => require(node.asText().matches(v.toString), s"Invalid format for $path"))
    }
    if (node.isNumber) {
      schema.get("minimum").foreach(v => require(node.asDouble() >= v.toString.toDouble, s"$path is below minimum $v"))
      schema.get("exclusiveMinimum").foreach(v => require(node.asDouble() > v.toString.toDouble, s"$path must exceed $v"))
      schema.get("maximum").foreach(v => require(node.asDouble() <= v.toString.toDouble, s"$path exceeds maximum $v"))
    }
  }

  private val mapper = new com.fasterxml.jackson.databind.ObjectMapper()
  private def tree(value: Any): JsonNode = mapper.readTree(JsonUtil.toJson(value))
}

object ScenarioContractExport {
  def main(args: Array[String]): Unit = {
    require(args.length == 1, "Usage: ScenarioContractExport output-directory")
    val directory = Path.of(args(0)); Files.createDirectories(directory)
    Files.writeString(directory.resolve("simulation.schema.json"), JsonUtil.toJson(ScenarioContracts.simulation))
    Files.writeString(directory.resolve("simulation.settings.schema.json"), JsonUtil.toJson(ScenarioContracts.execution))
    val catalog = SettingOwnership.keys.map(k => Map("key" -> k, "scope" -> SettingOwnership.scope(k).toString.toLowerCase,
      "applyPhase" -> (if (SettingOwnership.scope(k) == SettingOwnership.Scope.Infrastructure) "process-startup" else "preparation"), "runtimeEditable" -> false,
      "contract" -> SettingOwnership.property(k)))
    Files.writeString(directory.resolve("settings-catalog.json"), JsonUtil.toJson(Map("format" -> "htc.settings-catalog", "settings" -> catalog)))
  }
}
