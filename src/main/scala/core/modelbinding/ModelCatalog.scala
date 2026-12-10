package org.interscity.htc.core.modelbinding

import com.fasterxml.jackson.databind.{DeserializationFeature, JsonNode, ObjectMapper}
import com.fasterxml.jackson.core.JsonParser
import org.interscity.htc.core.change.{ChangeModel, ChangeSchema}
import org.interscity.htc.core.entity.configuration.Simulation
import org.interscity.htc.core.util.json.JsonUtil
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

final case class GlobalResource(id: String, loader: String, sourceType: String, path: String,
  sha256: Option[String] = None)
final case class ModelInstance(id: String, namespaces: Vector[String], parameters: Map[String, Any] = Map.empty,
  resources: Map[String, String] = Map.empty, bindings: Map[String, String] = Map.empty)

/** Modules supply contracts and local loaders; the engine never imports implementation types. */
trait ModelModule {
  def namespace: String
  def parameterSchema: String
  def defaults: Map[String, Any] = Map.empty
  def entitySchemas: Map[String, String] = Map.empty
  def resourceRoles: Map[String, Set[String]] = Map.empty
  def bindingRoles: Map[String, String] = Map.empty
  def multipleInstances: Boolean = true
  def initialSettings(parameters: String): Map[String, Any] = Map.empty
  def validate(simulation: Simulation, instance: ModelInstance): Unit = ()
  def configure(simulation: Simulation, instance: ModelInstance): Simulation = simulation
  def loadResource(resource: GlobalResource): AnyRef =
    throw new IllegalArgumentException(s"Unsupported resource loader '${resource.loader}'")
}

final class ModelCatalog(val modules: Vector[ModelModule]) {
  require(modules.map(_.namespace).distinct.size == modules.size, "duplicate model namespace in catalog")
  private val byNamespace = modules.map(m => m.namespace -> m).toMap
  private val mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
  private def module(namespace: String): ModelModule = byNamespace.getOrElse(namespace,
    throw new IllegalArgumentException(s"Unregistered model namespace '$namespace'"))

  def initialSettings(definitions: Vector[ChangeModel]): Map[String, Any] = {
    val entries = definitions.flatMap(d => d.namespaces.flatMap(ns =>
      byNamespace.get(ns).toVector.flatMap(_.initialSettings(d.parameters))))
    require(entries.map(_._1).distinct.size == entries.size, "multiple instances cannot share shared configuration keys")
    entries.toMap
  }

  def definitions(simulation: Simulation): Vector[ChangeModel] = {
    val instances = simulation.modelInstances
    val resources = simulation.globalDataSources
    require(instances.map(_.id).distinct.size == instances.size, "duplicate model id")
    require(resources.map(_.id).distinct.size == resources.size, "duplicate global resource id")
    val sources = resources.map(r => r.id -> r).toMap
    resources.foreach { r =>
      require(r.id.nonEmpty && r.path.nonEmpty && r.loader.nonEmpty, "empty global resource descriptor")
      require(Set("json", "sqlite")(r.sourceType), "unsupported global resource source type")
      require(r.sha256.forall(_.matches("[a-fA-F0-9]{64}")), "invalid resource SHA-256")
    }
    val namespaceCounts = instances.flatMap(_.namespaces).groupMapReduce(identity)(_ => 1)(_ + _)
    instances.map { instance =>
      require(instance.id.nonEmpty && instance.id.length <= 256, "invalid model id")
      require(instance.namespaces.nonEmpty && instance.namespaces.distinct.size == instance.namespaces.size,
        s"Model '${instance.id}' needs unique namespaces")
      val providers = instance.namespaces.map(module)
      providers.foreach(_.validate(simulation, instance))
      providers.foreach(m => require(m.multipleInstances || namespaceCounts(m.namespace) == 1,
        s"Model '${m.namespace}' currently uses JVM-wide state and supports one instance per execution"))
      def unique[V](entries: Vector[(String, V)], label: String): Map[String, V] = {
        require(entries.map(_._1).distinct.size == entries.size, s"Overlapping $label in model '${instance.id}'")
        entries.toMap
      }
      val roles = unique(providers.flatMap(_.resourceRoles), "resource roles")
      require(instance.resources.keySet.subsetOf(roles.keySet), s"Unknown resource role in '${instance.id}'")
      val descriptors = instance.resources.map { (role, id) =>
        val source = sources.getOrElse(id, throw new IllegalArgumentException(s"Unknown global resource '$id'"))
        require(roles(role)(source.loader), s"Loader '${source.loader}' cannot provide role '$role'")
        role -> source
      }
      val bindings = unique(providers.flatMap(_.bindingRoles), "binding roles")
      require(instance.bindings.keySet == bindings.keySet, s"Model '${instance.id}' requires bindings ${bindings.keySet}")
      instance.bindings.foreach { (role, id) =>
        require(id != instance.id, "model cannot bind itself")
        require(instances.exists(i => i.id == id && i.namespaces.contains(bindings(role))),
          s"Binding '$role' in '${instance.id}' requires namespace '${bindings(role)}' at '$id'")
      }
      val contracts = providers.map { m =>
        new ChangeSchema(m.parameterSchema)
        mapper.readTree(m.parameterSchema)
      }
      val schema = if (contracts.size == 1) contracts.head.deepCopy[com.fasterxml.jackson.databind.node.ObjectNode]()
      else {
        val allowed = Set("$schema", "$id", "type", "properties", "required", "additionalProperties", "title", "description")
        require(contracts.forall(s => s.fieldNames().asScala.forall(k => allowed(k) || k.startsWith("x-"))),
          "Composite namespaces need self-contained property contracts; use a single module for cross-field schemas")
        val properties = unique(contracts.flatMap(_.path("properties").fields().asScala.map(e => e.getKey -> e.getValue).toVector),
          "parameter names")
        val combined = mapper.createObjectNode()
        combined.put("$schema", "https://json-schema.org/draft/2020-12/schema")
        combined.put("type", "object"); combined.put("additionalProperties", false)
        val props = combined.putObject("properties")
        properties.foreach((k,v) => props.set[JsonNode](k,v))
        val required = combined.putArray("required")
        contracts.flatMap(_.path("required").elements().asScala.map(_.asText())).distinct.foreach(required.add)
        combined
      }
      val parameters = unique(providers.flatMap(_.defaults), "defaults") ++ instance.parameters
      val json = JsonUtil.toJson(parameters)
      new ChangeSchema(schema.toString).validate(mapper.readTree(json))
      ChangeModel(instance.id, instance.namespaces, json, schema.toString,
        unique(providers.flatMap(_.entitySchemas), "entity types"), descriptors, instance.bindings)
    }
  }

  /** Runs on an I/O dispatcher on each participant; only descriptors cross the control plane. */
  def load(definition: ChangeModel): Map[String, AnyRef] = {
    var loaded = Map.empty[String, AnyRef]
    try {
      definition.resources.foreach { (role, resource) =>
        val candidates = definition.namespaces.map(module).filter(_.resourceRoles.get(role).exists(_(resource.loader)))
        require(candidates.size == 1, s"Ambiguous resource loader for '$role'")
        val path = Path.of(resource.path)
        require(Files.isRegularFile(path), s"Global resource does not exist on this node: $path")
        resource.sha256.foreach { expected =>
          val digest = java.security.MessageDigest.getInstance("SHA-256")
          val input = Files.newInputStream(path)
          try {
            val buffer = new Array[Byte](1024 * 1024)
            var count = input.read(buffer)
            while (count != -1) { digest.update(buffer, 0, count); count = input.read(buffer) }
          } finally input.close()
          require(java.util.HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(expected),
            s"Global resource '${resource.id}' SHA-256 mismatch")
        }
        loaded += role -> candidates.head.loadResource(resource)
      }
      loaded
    } catch { case scala.util.control.NonFatal(e) =>
      loaded.values.toVector.distinct.foreach {
        case value: AutoCloseable => try value.close() catch { case scala.util.control.NonFatal(_) => () }
        case _ => ()
      }
      throw e
    }
  }
}

object ModelCatalogExport {
  def main(args: Array[String]): Unit = {
    require(args.length == 1, "Usage: ModelCatalogExport output-directory")
    val directory = Path.of(args(0)); Files.createDirectories(directory)
    val catalog = ModelBindings.active.modelModules.map { module =>
      require(module.namespace.matches("[a-zA-Z0-9._-]+"), "invalid namespace for schema export")
      val filename = s"${module.namespace}.parameters.schema.json"
      Files.writeString(directory.resolve(filename), module.parameterSchema)
      val entities = module.entitySchemas.map { (classType, schema) =>
        val file = classType.replace('.', '-') + ".schema.json"
        require(file.matches("[a-zA-Z0-9._-]+"), "invalid entity class for schema export")
        Files.writeString(directory.resolve(file), schema)
        classType -> file
      }
      Map("namespace" -> module.namespace, "parameters" -> filename, "entities" -> entities,
        "multipleInstances" -> module.multipleInstances, "resources" -> module.resourceRoles.view.mapValues(_.toVector.sorted).toMap,
        "bindings" -> module.bindingRoles)
    }
    Files.writeString(directory.resolve("index.json"), JsonUtil.toJson(Map("format" -> "htc.model-catalog", "models" -> catalog)))
  }
}
