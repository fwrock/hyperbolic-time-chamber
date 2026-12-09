package org.interscity.htc
package model.mobility.support.person

import org.interscity.htc.model.disruption.*
import model.mobility.entity.state.{PersonState, TripExecutionState}
import model.mobility.entity.state.plan.*
import core.entity.event.ActorInteractionEvent

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.util.json
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

class PersonEntryDecisionHandlerSpec extends AnyFlatSpec with Matchers {
  private class Fixture(worker: Option[Long] = None) {
    var tick = 10L
    val home = Activity("home", 1, AtTick(5))
    val pv = PrivateVehicleLeg(ConcreteMode.Car, Identify(id = 501, classType = "mobility.actor.Car"))
    var state = PersonState(cursor = PlanCursor(List(home, pv), RemainingQueue(List(Activity("work", 4, AtTick(200))))),
      tripExecution = TripExecutionState.Traveling(1, "trip1", 5),
      disruptionPolicy = DisruptionPolicy(acceptableDelayTicks = 0))
    val observation = DisruptionObservation(10, 10, true, 0.5, List("flood"))
    val offer = LinkEntryOffer(7, 2, 3, observation, 20, 40, EntryOfferToken(501, 10, List("flood"), 0.5, 40))
    val request = VehicleEntryDecisionRequest(501, 77, offer, 4, List(RoadHop(10, 3), RoadHop(11, 4)))
    val event = ActorInteractionEvent(10, 0, 501, "mobility.actor.Car", "", "mobility.actor.Car", data = request, resourceId = "", seq = 88)
    val replies = mutable.Buffer.empty[(Long, EntryDecision)]
    val queries = mutable.Buffer.empty[EntryRouteRequest]
    var localCalls = 0
    val options = EntryRouteOptions(Some(EntryRouteEstimate(request.remainingRoute, 50)),
      Some(EntryRouteEstimate(List(RoadHop(12, 4)), 30)), Some(30))
    val handler = new PersonEntryDecisionHandler(() => state, s => state = s, () => tick,
      (id, seq) => id == 501 && seq == 77, () => worker,
      (_, query) => { queries += query; () }, _ => { localCalls += 1; options },
      (_, _, seq, decision) => { replies += ((seq, decision)); () }, (_, _) => ())
  }
  "Person entry decisions" should "choose locally without advancing the activity plan" in {
    val f = new Fixture; val prefix = f.state.cursor
    f.handler.requested(f.event, f.request)
    f.replies.head._1 shouldBe 88L
    f.replies.head._2.action shouldBe EntryAction.Reroute
    f.state.currentPhysicalNodeId shouldBe Some(2L)
    f.state.cursor shouldBe prefix
    f.state.completedTrips shouldBe 0
    f.state.pendingEntryDecision shouldBe None
    f.state.entryDecisionMemory.lastRerouteTick shouldBe Some(10L)
  }
  it should "defer to accounted routing and preserve the reply obligation across a checkpoint" in {
    val f = new Fixture(Some(900)); f.handler.requested(f.event, f.request)
    f.localCalls shouldBe 0
    f.replies shouldBe empty
    f.queries should have size 1
    f.state = JsonUtil.fromJson[PersonState](json.JsonUtil.toJson(f.state))
    f.state.pendingEntryDecision.get.workerId shouldBe Some(900L)
    f.handler.completed(f.options)
    f.replies.head._1 shouldBe 88L
    f.state.pendingEntryDecision shouldBe None
    f.handler.completed(f.options)
    f.replies should have size 1
  }
  it should "answer stale or mismatched requests without mutating the person's plan" in {
    val f = new Fixture; val initial = f.state
    f.handler.requested(f.event, f.request.copy(tripRequestSeq = 76)) shouldBe false
    f.replies.head._2.action shouldBe EntryAction.Rejected
    f.state shouldBe initial
    f.handler.requested(f.event, f.request.copy(destinationNode = 999))
    f.replies.last._2.action shouldBe EntryAction.Rejected
    f.localCalls shouldBe 0
  }
  it should "not expose an unannounced clearance from the physical scenario" in {
    val f = new Fixture(Some(900)); f.handler.requested(f.event, f.request)
    f.queries.head.offer.observation.clearanceTick shouldBe None
  }
}
