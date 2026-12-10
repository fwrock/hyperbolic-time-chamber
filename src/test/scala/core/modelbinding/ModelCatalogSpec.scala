package org.interscity.htc.core.modelbinding

import org.interscity.htc.core.entity.configuration.Simulation
import org.interscity.htc.core.change.ChangeSchema
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.time.LocalDateTime

class ModelCatalogSpec extends AnyFlatSpec with Matchers {
  private val schema = """{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
    "properties":{"value":{"$ref":"#/$defs/number","x-htc-runtime-editable":true}},
    "$defs":{"number":{"type":"integer","minimum":0}},"required":["value"],"additionalProperties":false}"""
  private val module = new ModelModule {
    val namespace = "example"
    val parameterSchema = schema
    override val defaults: Map[String,Any] = Map("value" -> 1)
  }
  private val sim = Simulation("instances", "", startTick = 0L, startRealTime = LocalDateTime.of(2000,1,1,0,0),
    timeUnit = "seconds", timeStep = 1L, duration = 10L)

  "Model catalog" should "allow multiple isolated instances of implementations that support them" in {
    val definitions = new ModelCatalog(Vector(module)).definitions(sim.copy(modelInstances = Vector(
      ModelInstance("one",Vector("example")), ModelInstance("two",Vector("example"),Map("value" -> 2)))))
    definitions.map(_.id) shouldBe Vector("one","two")
    definitions.map(_.parameters) shouldBe Vector("""{"value":1}""", """{"value":2}""")
    definitions.head.schema should include("$defs")
    new ChangeSchema(definitions.head.schema).merge(definitions.head.parameters,"""{"value":3}""") shouldBe """{"value":3}"""
  }
  it should "keep required fields and reject invalid defaults or instance values" in {
    val catalog = new ModelCatalog(Vector(module))
    an[IllegalArgumentException] should be thrownBy catalog.definitions(sim.copy(modelInstances = Vector(
      ModelInstance("invalid",Vector("example"),Map("value" -> -1)))))
    val missingDefault = new ModelModule { val namespace = "required"; val parameterSchema = schema }
    an[IllegalArgumentException] should be thrownBy new ModelCatalog(Vector(missingDefault)).definitions(
      sim.copy(modelInstances = Vector(ModelInstance("invalid",Vector("required")))))
  }
}
