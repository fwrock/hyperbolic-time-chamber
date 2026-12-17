package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.rail.entity.event.data.SetLinkProtestCount
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class CivilProtestCouplingSpec extends AnyFlatSpec with Matchers {
  "CivilProtestCoupling" should "count active stationary participation once per assigned link and publish zero at the end" in {
    def presence(node: Long, status: CivilStatus = CivilStatus.Active, stationary: Boolean = true) =
      List(CivilPresence(0L, node, status, stationary, ParticipationPhase.Present))
    var state = CivilEnvironmentState(protestCoupling = Some(CivilProtestConfig(
      List(CivilProtestLink(10, List(1L)), CivilProtestLink(20, List(2L))), endTick = 100)),
      members = Map("a" -> presence(1), "b" -> presence(2), "c" -> presence(1, CivilStatus.Inactive),
        "d" -> presence(1, stationary = false)))
    val sent = mutable.ArrayBuffer.empty[(Long, SetLinkProtestCount)]
    val handler = new CivilProtestCoupling(() => state, s => state = s, (link, message) => sent += ((link, message)))
    handler.onTick(30) shouldBe Some(60L)
    sent.toList shouldBe List(10L -> SetLinkProtestCount(1, 1), 20L -> SetLinkProtestCount(1, 1))
    handler.onTick(60)
    sent.size shouldBe 2
    handler.onTick(100) shouldBe None
    sent.takeRight(2).map(_._2.count).toList shouldBe List(0, 0)
    JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(state)).protestPublications shouldBe state.protestPublications
  }

  it should "reject assigning the same presence node to multiple links" in {
    an[IllegalArgumentException] should be thrownBy CivilProtestConfig(
      List(CivilProtestLink(10, List(1L)), CivilProtestLink(20, List(1L))))
  }
}
