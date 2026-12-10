package org.interscity.htc.core.change

import org.interscity.htc.core.shared.SharedCodec
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

object ChangeFixtures {
  val schema = """{
    "$schema":"https://json-schema.org/draft/2020-12/schema", "type":"object",
    "$defs":{"positive":{"type":"integer","minimum":0}},
    "properties":{
      "value":{"$ref":"#/$defs/positive","x-htc-runtime-editable":true},
      "limit":{"type":"integer","readOnly":true,"x-htc-runtime-editable":true}
    }, "required":["value","limit"],"additionalProperties":false
  }"""
  val model = ChangeModel("test", Vector("example"), """{"value":1,"limit":100}""", schema,
    Map("example.Entity" -> schema))
}

class ChangeSchemaSpec extends AnyFlatSpec with Matchers {
  import ChangeFixtures.*
  "change contracts" should "validate Draft 2020-12 local references and reject uneditable fields" in {
    val policy = new ChangeSchema(schema)
    ChangeJson.objectValue(policy.merge(model.parameters, """{"value":2}""")).get("value").asInt() shouldBe 2
    List("""{"value":-1}""", """{"value":"2"}""", """{"limit":20}""", """{"other":1}""", "{}")
      .foreach(p => an[IllegalArgumentException] should be thrownBy policy.merge(model.parameters, p))
  }
  it should "validate the whole candidate with cross-field constraints before replacing a snapshot" in {
    val constrained = schema.dropRight(1) + """, "allOf":[{"if":{"properties":{"value":{"const":2}}},
      "then":{"properties":{"limit":{"const":200}}}}]}"""
    val policy = new ChangeSchema(constrained)
    an[IllegalArgumentException] should be thrownBy policy.merge(model.parameters, """{"value":2}""")
  }
  it should "reject remote schema references and duplicate JSON fields" in {
    an[IllegalArgumentException] should be thrownBy new ChangeSchema(schema.replace("#/$defs/positive", "https://example.com/schema"))
    an[Exception] should be thrownBy new ChangeSchema(schema).validatePatch("""{"value":1,"value":2}""")
  }
  "parameter snapshots" should "keep captured values coherent while subsequent reads observe the replacement" in {
    val data = new ParameterModel(model)
    val first = data.snapshot
    data.commit(1, ChangeRequest("run", "one", "test", """{"value":4}"""))
    first.get("value", SharedCodec.json[Int]("integer.v1")) shouldBe 1
    data.snapshot.get("value", SharedCodec.json[Int]("integer.v1")) shouldBe 4
    data.snapshot.revision shouldBe 1L
    an[IllegalArgumentException] should be thrownBy data.commit(1, ChangeRequest("run", "old", "test", """{"value":2}"""))
    data.snapshot.get("value", SharedCodec.json[Int]("integer.v1")) shouldBe 4
  }
  "change scheduling" should "reject released ticks and preserve admission order at the same tick" in {
    val agenda = new ChangeSchedule
    an[IllegalArgumentException] should be thrownBy agenda.reserve("past", 10, Some(10), 0, 100)
    agenda.reserve("first", 20, Some(10), 0, 100)
    agenda.reserve("second", 20, Some(10), 0, 100)
    agenda.reserve("first", 20, Some(10), 0, 100)
    agenda.pop() shouldBe ("first" -> 20L)
    agenda.pop() shouldBe ("second" -> 20L)
    agenda.next shouldBe None
  }
}
