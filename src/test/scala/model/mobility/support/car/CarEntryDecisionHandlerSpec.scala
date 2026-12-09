package org.interscity.htc
package model.mobility.support.car

import org.interscity.htc.model.disruption.*
import model.mobility.entity.state.CarState
import model.mobility.entity.state.enumeration.ActorTypeEnum

import org.interscity.htc.core.util.json
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

class CarEntryDecisionHandlerSpec extends AnyFlatSpec with Matchers {
  private class Fixture {
    var tick = 10L
    var state = CarState(startTick = 0, origin = 1, destination = 4, actorType = ActorTypeEnum.Car, size = 4.5)
    state.movableCurrentPath = Some((10, 2))
    state.movableBestRoute = Some(mutable.Queue((11L, 4L)))
    state.distance = 100
    val observation = DisruptionObservation(10, 10, true, 0.5, List("flood"))
    val offer = LinkEntryOffer(7, 1, 2, observation, 20, 40, EntryOfferToken(501, 10, List("flood"), 0.5, 40))
    val requests = mutable.Buffer.empty[VehicleEntryDecisionRequest]
    val schedules = mutable.Buffer.empty[Long]
    val reports = mutable.Buffer.empty[(Map[String, Any], String)]
    val finished = mutable.Buffer.empty[(Long, String)]
    val handler = new CarEntryDecisionHandler(() => state, () => tick, () => 501L,
      () => Some((1L, "mobility.actor.Person", 77L)), () => 4L,
      (_, _, request) => { requests += request; () }, at => { schedules += at; () }, () => (),
      (node, reason) => { finished += ((node, reason)); () }, (data, label) => { reports += ((data, label)); () })
  }
  "Car entry offers" should "await the Person before committing movement and preserve distance" in {
    val f = new Fixture; f.handler.offered(f.offer)
    f.state.pendingEntryOffer shouldBe Some(f.offer)
    f.requests.head.tripRequestSeq shouldBe 77L
    f.requests.head.remainingRoute shouldBe List(RoadHop(10, 2), RoadHop(11, 4))
    f.schedules shouldBe empty
    f.state.distance shouldBe 100.0
    f.state.journey.reservedAdmissionLink shouldBe None
    f.handler.decided(EntryDecision(EntryAction.Enter, EntryDecisionReason.AcceptableDelay))
    f.state.entryOfferConsent shouldBe Some(f.offer.token)
    f.state.journey.recoveryEntryOrigin shouldBe Some(1L)
    f.schedules.toList shouldBe List(11L)
  }
  it should "ignore early scheduled wakes while waiting, including after JSON restoration" in {
    val f = new Fixture; f.handler.offered(f.offer)
    f.handler.decided(EntryDecision(EntryAction.Wait, EntryDecisionReason.UnknownClearance, Some(30L)))
    f.state = JsonUtil.fromJson[CarState](json.JsonUtil.toJson(f.state))
    f.handler.deferEarlyWake() shouldBe true
    f.state.entryOfferConsent shouldBe None
    f.tick = 30
    f.handler.deferEarlyWake() shouldBe false
    f.state.entryReconsiderTick shouldBe None
    val intervals = f.reports.filter(_._2 == "disruption_wait_interval")
    intervals.size shouldBe 1
    intervals.head._1("duration_ticks") shouldBe 20L
    intervals.head._1("horizon_truncated") shouldBe false
    f.handler.deferEarlyWake() shouldBe false
    f.reports.count(_._2 == "disruption_wait_interval") shouldBe 1
  }
  it should "report only elapsed waiting at the horizon without changing simulation state" in {
    val f = new Fixture; f.handler.offered(f.offer)
    f.handler.decided(EntryDecision(EntryAction.Wait, EntryDecisionReason.UnknownClearance, Some(100L)))
    f.handler.finalizeWait(25)
    val waits = f.reports.filter(_._2 == "disruption_wait_interval")
    waits.size shouldBe 1
    waits.head._1("duration_ticks") shouldBe 15L
    waits.head._1("horizon_truncated") shouldBe true
    f.state.disruptionWait.map(_.beginTick) shouldBe Some(10L)
  }
  it should "install a detour from the reached node without restarting the trip" in {
    val f = new Fixture; f.handler.offered(f.offer)
    f.handler.decided(EntryDecision(EntryAction.Reroute, EntryDecisionReason.BetterDetour, route = List(RoadHop(12, 4))))
    f.state.currentPath shouldBe None
    f.state.bestRoute.get.toList shouldBe List((12L, 4L))
    f.state.distance shouldBe 100.0
    f.state.journey.sumoRerouteNo shouldBe 1
    f.finished shouldBe empty
  }
  it should "delegate activity changes at the actual node and reject malformed detours" in {
    val f = new Fixture; f.handler.offered(f.offer)
    intercept[IllegalArgumentException](f.handler.decided(EntryDecision(EntryAction.Reroute,
      EntryDecisionReason.BetterDetour, route = List(RoadHop(10, 4)))))
    f.handler.decided(EntryDecision(EntryAction.ChangePlan, EntryDecisionReason.ExplicitPolicy))
    f.finished.toList shouldBe List((1L, "disruption_entry_plan_change"))
  }
}
