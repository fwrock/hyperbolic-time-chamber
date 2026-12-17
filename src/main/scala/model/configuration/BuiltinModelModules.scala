package org.interscity.htc.model.configuration

import org.interscity.htc.core.modelbinding.{GlobalResource, ModelInstance, ModelModule}
import org.interscity.htc.core.entity.configuration.Simulation
import org.interscity.htc.core.util.scenario.SettingOwnership
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.CivilActorClasses
import com.fasterxml.jackson.databind.ObjectMapper
import scala.jdk.CollectionConverters.*

/** Existing model utilities have JVM-wide graph/configuration caches; do not silently alias instances. */
object BuiltinModelModules {
  private val parametersCodec = org.interscity.htc.core.shared.SharedCodec.json[Map[String, Any]]("htc:model-parameters")
  private val pluginsCodec = org.interscity.htc.core.shared.SharedCodec.json[Map[String, Map[String,String]]]("htc:model-plugins")
  val BicycleSpeed = "htc.mobility.meso.bicycle-speed-mps"
  val environmentSchema: String = JsonUtil.toJson(Map(
    "$schema" -> "https://json-schema.org/draft/2020-12/schema", "$id" -> "htc:model/civil/entity/environment",
    "type" -> "object", "additionalProperties" -> false,
    "properties" -> Map("legitimacy" -> Map("type" -> "number", "minimum" -> 0, "maximum" -> 1,
      "x-htc-runtime-editable" -> true))))

  def forRuntime(loadRoad: GlobalResource => AnyRef): Vector[ModelModule] = {
    def coupling(key: String): Boolean = key.startsWith("htc.civil.road-coupling.")
    val keys = SettingOwnership.keys.filter(k => SettingOwnership.scope(k) == SettingOwnership.Scope.Model)
    def module(ns: String, selected: List[String]): ModelModule = new ModelModule {
      val namespace = ns
      override val multipleInstances = false
      override val defaults: Map[String, Any] = selected.map(k => k -> (if (SettingOwnership.modelDefaults.getIsNull(k)) null else SettingOwnership.modelDefaults.getValue(k).unwrapped())).toMap
      val parameterSchema: String = {
        val props = selected.map { key =>
          key -> (SettingOwnership.property(key) ++ Map("x-htc-runtime-editable" -> (key == BicycleSpeed)))
        }.toMap
        val extra = if (ns == "mobility") Map[String, Any](
          "modeChoice" -> Map("type" -> "object", "additionalProperties" -> false, "properties" -> Map(
            "enabled" -> Map("type" -> "boolean"), "includedModes" -> Map("type" -> "array", "uniqueItems" -> true,
              "items" -> Map("type" -> "string", "enum" -> List("car","bicycle","motorcycle","bus","subway","walk"))))),
          "plugins" -> Map("type" -> "object", "additionalProperties" -> Map("type" -> "object",
            "additionalProperties" -> Map("type" -> "string")))) else Map.empty
        JsonUtil.toJson(Map("$schema" -> "https://json-schema.org/draft/2020-12/schema",
          "$id" -> s"htc:model/$ns/parameters", "type" -> "object", "additionalProperties" -> false,
          "properties" -> (props ++ extra)))
      }
      override val entitySchemas = if (ns == "civil") Map(CivilActorClasses.Environment -> environmentSchema) else Map.empty
      override val resourceRoles = if (ns == "mobility") Map("roadNetwork" -> Set("road-network"),
        org.interscity.htc.model.spatial.walking.SpatialTopologyResources.Role ->
          Set(org.interscity.htc.model.spatial.walking.SpatialTopologyResources.Loader)) else Map.empty
      override val bindingRoles = if (ns == "civil-mobility") Map("civil" -> "civil", "mobility" -> "mobility") else Map.empty
      override def initialSettings(parameters: String): Map[String, Any] =
        parametersCodec.decode(parameters).filter((k,_) => selected.contains(k))
      override def validate(simulation: Simulation, instance: ModelInstance): Unit = {
        if (ns == "civil" && simulation.actorsDataSources.exists(_.classType.stripPrefix("org.interscity.htc.model.") == CivilActorClasses.PoliceTeam))
          require(simulation.dynamicActorTypes.exists(_.stripPrefix("org.interscity.htc.model.") == CivilActorClasses.ArrestTeam),
            "PoliceTeam requires civil.actor.ArrestTeam in dynamicActorTypes")
        if (ns == "civil" && simulation.actorsDataSources.exists(s => CivilActorClasses.isMobileCivil(s.classType))) {
          require(simulation.modelInstances.exists(i => i.namespaces.contains("civil-mobility") &&
            i.bindings.get("civil").contains(instance.id)),
            "Mobile civil actors require a civil-mobility model bound to their civil instance")
        }
      }
      override def configure(simulation: Simulation, instance: ModelInstance): Simulation = {
        if (ns != "mobility") return simulation
        val json = new ObjectMapper().readTree(JsonUtil.toJson(instance.parameters))
        val mode = json.path("modeChoice")
        val path = instance.resources.get("roadNetwork").map(id => simulation.globalDataSources.find(_.id == id).get.path)
        simulation.copy(cityMapFile = path.orElse(simulation.cityMapFile),
          enableDynamicModeChoice = mode.path("enabled").asBoolean(false),
          modeChoiceIncludedModes = Option(mode.get("includedModes")).map(_.elements().asScala.map(_.asText()).toList),
          modelPlugins = Option(json.get("plugins")).map(n => pluginsCodec.decode(n.toString)).getOrElse(Map.empty))
      }
      override def loadResource(resource: GlobalResource): AnyRef = {
        require(ns == "mobility", "unsupported model resource namespace")
        if (resource.loader == org.interscity.htc.model.spatial.walking.SpatialTopologyResources.Loader)
          return org.interscity.htc.model.spatial.walking.SpatialTopologyResources.load(resource)
        require(resource.loader == "road-network", "unsupported model resource")
        require((resource.sourceType == "sqlite") == resource.path.endsWith(".db"),
          "road-network SQLite resources require a .db path; JSON resources must not use .db")
        loadRoad(resource)
      }
    }
    Vector(module("mobility", keys.filterNot(_.startsWith("htc.civil."))),
      module("civil", keys.filter(k => k.startsWith("htc.civil.") && !coupling(k))),
      module("civil-mobility", keys.filter(coupling)))
  }
}
