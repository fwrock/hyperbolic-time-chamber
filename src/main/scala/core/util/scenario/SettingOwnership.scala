package org.interscity.htc
package core.util.scenario

import core.api.SimulatorSettingsRegistry
import core.util.SimulationClock

import com.typesafe.config.{Config, ConfigFactory, ConfigValueType}

import scala.jdk.CollectionConverters.*

/** Ownership rules for the current model, execution and deployment inputs. */
object SettingOwnership {
  enum Scope {
    case Model, Observation, Execution, Infrastructure, Canonical
  }
  import Scope.*

  private val canonical = Set("htc.simulation.duration", SimulationClock.Setting, "htc.simulation.id",
    "htc.model.namespace", "htc.mobility.city-map-file", "htc.mobility.transit-map-file",
    "htc.mobility.transit-routes-file", "htc.partial.selection-file", "htc.partial.filterable-classes",
    "htc.partial.report-file", "htc.modifications.files", "htc.load-filter.include-classes",
    "htc.load-filter.exclude-classes", "htc.load-filter.transforms", "htc.warmup.targets")
  private val observations = Set("htc.report-manager.kafka.micro-update-report-every",
    "htc.report-manager.enabled", "htc.report-manager.default-enabled")
  private val model = Set("htc.person.truncate-schedule-beyond-duration",
    "htc.mobility.meso.entry-density", "htc.mobility.meso.bicycle-speed-mps",
    "htc.mobility.mode-choice.private-cost-model", "htc.mobility.load-policy.transit-trip-policy",
    "htc.mobility.enable-pedestrian-routing", "htc.routing.cache-strategy", "htc.routing.use-dynamic-weights",
    "htc.routing.link-cost.publish-interval", "htc.routing.link-cost.cache-ttl",
    "htc.routing.link-cost.congestion-weight", "htc.routing.link-cost.incident-weight",
    "htc.routing.link-cost.incident-multiplier", "htc.routing.link-cost.speed-reduction-threshold",
    "htc.routing.ch.rebuild-block-threshold-factor", "htc.routing.ch.rebuild-scheduled-ticks",
    "htc.meso.immediate-node-transfer", "htc.meso.carry-rounding")
  private val infrastructureSuffixes = Set("host", "port", "password", "username", "database", "bootstrap-servers", "run-id")
  private val executionKeys = Set("htc.routing.accounted.worker-ids", "htc.mobility.landmark-threads",
    "htc.mobility.landmark-count", "htc.mobility.landmark-selection", "htc.mobility.landmark-builder",
    "htc.mobility.enable-ch", "htc.warmup.max-workers-per-node",
    "htc.mobility.delegated-entry-scheduling",
    "htc.mobility.micro-delegated-scheduling",
    "htc.mobility.leave-without-reply",
    "htc.mobility.link-owned-exit",
    "htc.mobility.link-requests-access",
    "htc.mobility.link-leaves-at-grant",
    "htc.mobility.link-permits",
    "htc.mobility.link-permits-max-budget",
    "htc.mobility.link-permits-reserve-fraction")

  def scope(key: String): Scope =
    if (canonical(key)) Canonical
    else if (observations(key)) Observation
    else if (model(key) || key.startsWith("htc.civil.")) Model
    else if (SimulatorSettingsRegistry.isSecret(key) || infrastructureSuffixes(key.split('.').last)) Infrastructure
    else if (executionKeys(key) || key.startsWith("htc.time-manager.") || key.startsWith("htc.time-warp.") ||
      key.startsWith("htc.load-balance-manager.") || key.startsWith("htc.progressive-load.") ||
      key.startsWith("htc.post-load-registration.") || key.startsWith("htc.report-manager.")) Execution
    else Infrastructure

  def executionGroup(key: String): String =
    if (key.startsWith("htc.time-manager.") || key.startsWith("htc.time-warp.")) "synchronization"
    else if (key.startsWith("htc.report-manager.")) "reporters"
    else if (key.startsWith("htc.load-balance-manager.")) "allocation"
    else "execution"

  private lazy val declared: Map[String, com.typesafe.config.ConfigValue] = {
    def leaves(value: com.typesafe.config.ConfigValue, prefix: String): Map[String, com.typesafe.config.ConfigValue] =
      value match {
        case o: com.typesafe.config.ConfigObject => o.asScala.toMap.flatMap((k,v) => leaves(v, s"$prefix.$k"))
        case leaf => Map(prefix -> leaf)
      }
    leaves(SimulatorSettingsRegistry.declaredDefaults.getConfig("htc").root(), "htc")
  }
  lazy val keys: List[String] = declared.keys.toList.sorted

  def requireScope(key: String, expected: Scope, location: String): Unit = {
    require(keys.contains(key), s"Unknown parameter '$key' in $location")
    require(scope(key) == expected, s"Parameter '$key' belongs to ${scope(key)}, not $location")
  }

  /** Model defaults ignore deployment env substitutions in the structured experiment format. */
  def modelDefaults: Config = {
    val values = declared
    keys.filter(k => scope(k) == Model || scope(k) == Observation)
      .foldLeft(ConfigFactory.empty())((c, k) => c.withValue(k, values(k)))
  }

  private val positiveIntegers = Set("htc.report-manager.link-summary-window-ticks", "htc.time-manager.total-instances", "htc.time-manager.max-instances-per-node",
    "htc.time-manager.node-local.workers-per-node", "htc.warmup.max-workers-per-node",
    "htc.mobility.landmark-threads", "htc.mobility.landmark-count", "htc.mobility.link-permits-max-budget")

  /** Same property definitions are exported as JSON Schema and used by the structured decoder. */
  def property(key: String): Map[String, Any] = {
    val value = declared(key)
    val tpe = value.valueType() match {
      case ConfigValueType.BOOLEAN => "boolean"
      case ConfigValueType.NUMBER => if (positiveIntegers(key) || key == "htc.civil.adhesion.seed" || key == "htc.time-manager.node-local.nodes" ||
        key == "htc.report-manager.kafka.micro-update-report-every" || key.endsWith("number-of-instances") ||
        key.endsWith("number-of-instances-per-node") || key.endsWith("workers-per-node")) "integer" else "number"
      case ConfigValueType.LIST => "array"
      case ConfigValueType.OBJECT => "object"
      case ConfigValueType.NULL =>
        if (key == "htc.civil.adhesion.kind" || key == "htc.civil.event-id") "string"
        else if (key.endsWith("hardship") || key.endsWith("risk-aversion") ||
          key == "htc.civil.adhesion.probability-per-evaluation") "number" else "integer"
      case _ => "string"
    }
    val bounds = if (positiveIntegers(key) || key.endsWith("number-of-instances") ||
        key.endsWith("number-of-instances-per-node")) Map[String, Any]("minimum" -> 1)
      else if (key == "htc.civil.adhesion.probability-per-evaluation") Map[String, Any]("minimum" -> 0, "maximum" -> 1)
      else if (key == "htc.civil.event-end-tick") Map[String, Any]("minimum" -> 1)
      else if (key == "htc.mobility.meso.bicycle-speed-mps") Map[String, Any]("exclusiveMinimum" -> 0)
      else if (key == "htc.report-manager.kafka.micro-update-report-every") Map[String, Any]("minimum" -> 0)
      else Map.empty[String, Any]
    Map[String, Any]("type" -> (if (value.valueType() == ConfigValueType.NULL) List(tpe, "null") else tpe),
      "x-htc-scope" -> scope(key).toString.toLowerCase,
      "x-htc-apply-phase" -> (if (scope(key) == Infrastructure) "process-startup" else "preparation")) ++ bounds ++
      (if (tpe == "array") SimulatorSettingsRegistry.options.get(key)
        .map(o => Map[String, Any]("items" -> Map("type" -> "string", "enum" -> o))).getOrElse(Map.empty[String, Any])
       else Map.empty[String, Any]) ++
      (if (key == "htc.civil.adhesion.kind") Map("enum" -> List("Scheduled", "Probability", "Model", "Never", null))
       else SimulatorSettingsRegistry.options.get(key).filter(_ => tpe != "array").map(o => Map("enum" -> o)).getOrElse(Map.empty))
  }
}
