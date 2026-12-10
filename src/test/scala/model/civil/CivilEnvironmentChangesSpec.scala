package org.interscity.htc.model.civil

import org.interscity.htc.core.change.ChangeSchema
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{CivilEnvironmentChanges, CivilNeighborhood}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilEnvironmentChangesSpec extends AnyFlatSpec with Matchers {
  "Civil environment change" should "affect observations while preserving the explicit legitimacy schedule and population" in {
    val state = CivilEnvironmentState(legitimacy = 0.8,
      legitimacyChanges = List(CivilLegitimacyChange(100, 0.3)),
      members = Map("civilian" -> List(CivilPresence(0L, 1L, CivilStatus.Active))))
    val handler = new CivilEnvironmentChanges("society")
    val schema = new ChangeSchema(handler.schema)
    val json = schema.merge(handler.parameters(state), """{"legitimacy":0.6}""")
    val next = handler.applyParameters(state, json)
    CivilNeighborhood.observe(state,"observer",1L,10L).legitimacy shouldBe 0.8
    CivilNeighborhood.observe(next,"observer",1L,10L).legitimacy shouldBe 0.6
    CivilNeighborhood.observe(next,"observer",1L,100L).legitimacy shouldBe 0.3
    next.members shouldBe state.members
    an[IllegalArgumentException] should be thrownBy schema.merge(json,"""{"legitimacy":1.1}""")
  }
}
