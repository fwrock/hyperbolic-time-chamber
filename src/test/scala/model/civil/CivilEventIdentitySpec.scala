package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.entity.state.CivilConfig
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilEventIdentitySpec extends AnyFlatSpec with Matchers {
  "Civil event identity" should "survive both native activity codecs and legacy activities without a tag" in {
    val hybrid = org.interscity.htc.model.hybrid.entity.state.plan.Activity("civil_participation", 2,
      org.interscity.htc.model.hybrid.entity.state.plan.AtTick(300), Some("march"))
    JsonUtil.fromJson[org.interscity.htc.model.hybrid.entity.state.plan.Activity](JsonUtil.toJson(hybrid)) shouldBe hybrid
    val mobility = org.interscity.htc.model.mobility.entity.state.plan.Activity("civil_participation", 2,
      org.interscity.htc.model.mobility.entity.state.plan.AtTick(300), Some("march"))
    JsonUtil.fromJson[org.interscity.htc.model.mobility.entity.state.plan.Activity](JsonUtil.toJson(mobility)) shouldBe mobility
    JsonUtil.fromJson[org.interscity.htc.model.hybrid.entity.state.plan.Activity](
      """{"kind":"Activity","activityType":"home","nodeId":1,"endTime":{"kind":"AtTick","tick":10}}""").eventId shouldBe None
  }

  it should "read an explicit event identity and reject an empty one" in {
    CivilConfig.fromConfig(ConfigFactory.parseString("htc.civil.event-id=\"march\"")).eventId shouldBe Some("march")
    an[IllegalArgumentException] should be thrownBy CivilConfig(eventId = Some(" "))
  }
}
