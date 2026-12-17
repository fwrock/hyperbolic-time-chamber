package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.{RailRoadLink, RailStationProtestPolicy}
import org.interscity.htc.model.rail.entity.event.data.{SetLinkProtestCount, SetStationRestriction}
import org.interscity.htc.model.rail.entity.event.enumeration.{RailRestrictionCause, RailCommandStatus}
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class RailStationClosureSpec extends AnyFlatSpec with Matchers {
  "RailStationCatchment" should "use network distance, walk against road direction and deduplicate accesses" in {
    val roads = List(RailRoadLink(1, 2, 1, 100), RailRoadLink(2, 2, 3, 100),
      RailRoadLink(3, 3, 4, 100), RailRoadLink(4, 8, 9, 1), RailRoadLink(5, 1, 5, 10, false))
    RailStationCatchment.links(List(1, 2), 50, roads) shouldBe List(1L, 2L)
    RailStationCatchment.links(List(1), 100, roads) shouldBe List(1L, 2L)
    RailStationCatchment.links(List(1), 200, roads) shouldBe List(1L, 2L, 3L)
  }

  "RailProtestPolicyHandler" should "sum actual link populations and close or reopen only on changed decisions" in {
    val assignment = RailStationAssignment(101, true, List(RailServiceKey("A", "outbound")))
    var state = RailServiceManagerState(lines = List("A"), stations = List(assignment),
      registeredStations = Map("101" -> assignment),
      protestPolicies = List(RailStationProtestPolicy(101, List(1L), 1000, 500, List(10L, 11L, 12L))))
    var counts = Map(10L -> RailProtestObservation(100, 0), 11L -> RailProtestObservation(250, 0), 12L -> RailProtestObservation(150, 0))
    val sent = mutable.ArrayBuffer.empty[SetStationRestriction]
    val handler = new RailProtestPolicyHandler(() => state, s => state = s, id => counts.get(id),
      (_, c) => sent += c, (_, _) => ())
    handler.evaluate(60)
    sent.toList shouldBe List(SetStationRestriction(RailRestrictionCause.Protest, 1, true))
    state.protestDecisions("101").observedCount shouldBe 500L
    handler.evaluate(120)
    sent.size shouldBe 1
    counts = counts.removed(12L)
    handler.evaluate(180)
    sent.size shouldBe 1
    counts = counts.updated(12L, RailProtestObservation(0, 190))
    handler.evaluate(200)
    sent.last shouldBe SetStationRestriction(RailRestrictionCause.Protest, 2, false)
    val restored = JsonUtil.fromJson[RailServiceManagerState](JsonUtil.toJson(state))
    restored shouldBe state
  }

  it should "keep the current decision when an observation comes from a future tick" in {
    val assignment = RailStationAssignment(101, true, List(RailServiceKey("A", "outbound")))
    var state = RailServiceManagerState(lines = List("A"), stations = List(assignment),
      registeredStations = Map("101" -> assignment),
      protestPolicies = List(RailStationProtestPolicy(101, List(1L), 10, 5, List(10L))))
    val handler = new RailProtestPolicyHandler(() => state, s => state = s, _ => Some(RailProtestObservation(10, 100)),
      (_, _) => fail("future observations must not close a station"), (_, _) => ())
    handler.evaluate(60)
    state.protestDecisions shouldBe empty
  }

  "RailStationControlHandler" should "validate authority and revisions and preserve overlapping restrictions" in {
    val close = SetStationRestriction(RailRestrictionCause.Protest, 1, true)
    val (unchanged, rejected) = RailStationControlHandler.applyCommand(RailStationControl(), close, false, 1)
    unchanged.accessAllowed shouldBe true
    rejected.status shouldBe RailCommandStatus.Unauthorized
    val (closed, applied) = RailStationControlHandler.applyCommand(unchanged, close, true, 2)
    closed.accessAllowed shouldBe false
    closed.alightingAllowed shouldBe false
    applied.status shouldBe RailCommandStatus.Applied
    RailStationControlHandler.applyCommand(closed, close, true, 3)._2.status shouldBe RailCommandStatus.AlreadyApplied
    RailStationControlHandler.applyCommand(closed, close.copy(closed = false), true, 3)._2.status shouldBe RailCommandStatus.Conflict
    val maintenance = SetStationRestriction(RailRestrictionCause.Maintenance, 1, true)
    val both = RailStationControlHandler.applyCommand(closed, maintenance, true, 3)._1
    val stillClosed = RailStationControlHandler.applyCommand(both, close.copy(revision = 2, closed = false), true, 4)._1
    stillClosed.accessAllowed shouldBe false
    RailStationControlHandler.applyCommand(stillClosed, close, true, 5)._2.status shouldBe RailCommandStatus.Obsolete
    val open = RailStationControlHandler.applyCommand(stillClosed, maintenance.copy(revision = 2, closed = false), true, 6)._1
    open.accessAllowed shouldBe true
    JsonUtil.fromJson[RailStationControl](JsonUtil.toJson(open)) shouldBe open
  }

  "LinkProtestHandler" should "accept only the configured civil environment and newer revisions, including zero" in {
    val initial = Some(LinkProtestState(9))
    LinkProtestHandler.update(initial, 8, true, SetLinkProtestCount(1, 500), 2) shouldBe initial
    LinkProtestHandler.update(initial, 9, false, SetLinkProtestCount(1, 500), 2) shouldBe initial
    val full = LinkProtestHandler.update(initial, 9, true, SetLinkProtestCount(1, 500), 2)
    full.get.count shouldBe 500
    LinkProtestHandler.update(full, 9, true, SetLinkProtestCount(1, 0), 3) shouldBe full
    LinkProtestHandler.update(full, 9, true, SetLinkProtestCount(2, 0), 4).get.count shouldBe 0
  }
}
