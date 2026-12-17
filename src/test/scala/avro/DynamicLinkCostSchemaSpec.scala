package org.interscity.htc.avro

import org.interscity.htc.avro.model.hybrid.routing.DynamicLinkCostEvent
import org.apache.avro.Schema
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.jdk.CollectionConverters.*

class DynamicLinkCostSchemaSpec extends AnyFlatSpec with Matchers {
  "The routing cost event schema" should "use Avro string primitives for link and optional node identifiers" in {
    val schema = new Schema.Parser().parse(DynamicLinkCostEvent.getClassSchema)
    schema.getField("linkId").schema().getType shouldBe Schema.Type.STRING
    schema.getField("nodeId").schema().getTypes.asScala.map(_.getType).toVector shouldBe
      Vector(Schema.Type.NULL, Schema.Type.STRING)
  }
}
