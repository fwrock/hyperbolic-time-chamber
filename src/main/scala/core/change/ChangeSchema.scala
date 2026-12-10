package org.interscity.htc.core.change

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.{JsonSchemaFactory, SpecVersion}
import scala.jdk.CollectionConverters.*

private[change] object ChangeJson {
  val mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
  def objectValue(json: String): ObjectNode = {
    require(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 262144, "change document exceeds 256 KiB")
    val value = mapper.readTree(json)
    require(value != null && value.isObject, "change document must be an object")
    value.asInstanceOf[ObjectNode]
  }
}

/** External references are rejected before compiling so actor validation cannot perform network I/O. */
final class ChangeSchema(json: String) {
  import ChangeJson.*
  private val root = objectValue(json)
  require(root.path("$schema").asText() == "https://json-schema.org/draft/2020-12/schema", "expected JSON Schema Draft 2020-12")
  require(root.path("type").asText() == "object" && root.path("properties").isObject,
    "change schema needs object properties")
  private def checkRefs(node: JsonNode, top: Boolean = false): Unit = {
    if (node.isObject) node.fields().asScala.foreach { e =>
      if (Set("$ref", "$dynamicRef")(e.getKey))
        require(e.getValue.isTextual && e.getValue.asText().startsWith("#"), "bundle schema references under $defs")
      else if (e.getKey == "$id") require(top, "nested schema identifiers are not supported")
      checkRefs(e.getValue)
    }
    else if (node.isArray) node.elements().asScala.foreach(n => checkRefs(n))
  }
  checkRefs(root, true)
  private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
  private val compiled = factory.getSchema(root)
  private val editable = root.path("properties").fields().asScala.collect {
    case e if e.getValue.path("x-htc-runtime-editable").asBoolean(false) && !e.getValue.path("readOnly").asBoolean(false) => e.getKey
  }.toSet
  private val patchDefinition = mapper.createObjectNode()
  patchDefinition.put("$schema", "https://json-schema.org/draft/2020-12/schema")
  patchDefinition.put("type", "object")
  patchDefinition.put("additionalProperties", false)
  patchDefinition.set[JsonNode]("properties", root.get("properties"))
  if (root.has("$defs")) patchDefinition.set[JsonNode]("$defs", root.get("$defs"))
  private val patchCompiled = factory.getSchema(patchDefinition)

  def validate(value: JsonNode): Unit = {
    val errors = compiled.validate(value).asScala.toVector.map(_.getMessage).sorted
    require(errors.isEmpty, errors.mkString("; "))
  }
  def validatePatch(json: String): ObjectNode = {
    val patch = objectValue(json)
    require(patch.size() > 0, "empty change")
    require(patch.fieldNames().asScala.forall(editable), "change includes a field that is not runtime editable")
    val errors = patchCompiled.validate(patch).asScala.toVector.map(_.getMessage).sorted
    require(errors.isEmpty, errors.mkString("; "))
    patch
  }
  def merge(current: String, patch: String): String = {
    val next = objectValue(current)
    validatePatch(patch).fields().asScala.foreach(e => next.set[JsonNode](e.getKey, e.getValue))
    validate(next)
    next.toString
  }
  def sameDefinition(other: String): Boolean = root == objectValue(other)
}

/** A model supplies a pure, local state transformation; it must not start a reply-producing round-trip. */
trait EntityChangeHandler[S] {
  def modelId: String
  def classType: String
  def schema: String
  def parameters(state: S): String
  def applyParameters(state: S, parameters: String): S
}
