package org.interscity.htc
package model.mobility.support.person

import model.disruption.*
import model.mobility.entity.state.{PersonState, TripExecutionState}
import model.mobility.entity.state.plan.*
import model.mobility.entity.event.data.person.{StartTripData, TripCompletedData}
import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class PersonDisruptionSpec extends AnyFlatSpec with Matchers {
  private val vehicle = Identify(id = 501L, classType = "mobility.actor.Car")
  private val carLeg = PrivateVehicleLeg(ConcreteMode.Car, vehicle)
  private val home = Activity("home", 1, AtTick(10))
  private val shop = Activity("shopping", 3, AtTick(500))
  private val work = Activity("work", 4, AtTick(1000))
  private class Fixture(response: JourneyResponse = JourneyResponse.Reroute) {
    val sent = mutable.Buffer.empty[Any]
    val reports = mutable.Buffer.empty[(Map[String, Any], String)]
    val report: (Map[String, Any], String) => Unit = (data, label) => { reports += ((data, label)); () }
    val noop: String => Unit = _ => ()
    val send: (Long, String, Any, String, Any) => Unit = (_, _, d, _, _) => { sent += d; () }
    val manager = new PersonPlanManager("1", new PersonWalkingTripHandler("1", report, noop, noop),
      new PersonPTTripHandler("1", report, send, noop), new PersonPrivateVehicleTripHandler("1", send, noop),
      new PersonMetricsReporter("1", report, noop), report, send, noop, noop)
    val state = PersonState(originalPlan = List(home, carLeg, shop, carLeg, work),
      cursor = PlanCursor(List(home, carLeg), RemainingQueue(List(shop, carLeg, work))),
      tripExecution = TripExecutionState.Traveling(1, "trip1", 10, accumulatedDistance = 25),
      disruptionPolicy = DisruptionPolicy(response, 60))
    def completion(reason: String = "disruption_boundary", node: Long = 2) = TripCompletedData(
      vehicleId = 501, personId = 1, distanceTraveled = 100, travelTime = 20, finalNode = node,
      completionTick = 30, completionReason = reason,
      disruptionObservations = List(DisruptionObservation(12, 30, false, 0, List("block"))))
    def handle(reason: String = "disruption_boundary") = manager.handleVehicleTripCompleted(state, completion(reason), 30)
  }
  "Person disruption decisions" should "reroute from the actual boundary without claiming activity arrival" in {
    val f = new Fixture()
    val result = f.handle().asInstanceOf[PlanStepResult.LegStarted]
    val start = f.sent.last.asInstanceOf[StartTripData]
    start.origin shouldBe 2L; start.destination shouldBe 3L
    start.avoidLinks shouldBe Set(12L)
    start.disruptionRecovery shouldBe true
    result.state.completedTrips shouldBe 0
    result.state.cursor.executed shouldBe f.state.cursor.executed
    result.state.currentPhysicalNodeId shouldBe Some(2L)
    result.state.vehicleCurrentNode("car") shouldBe 2L
    result.state.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 125.0
  }
  it should "return by a real new vehicle leg and record canceled future activities" in {
    val f = new Fixture(JourneyResponse.ReturnToOrigin)
    val result = f.handle().asInstanceOf[PlanStepResult.LegStarted]
    val start = f.sent.last.asInstanceOf[StartTripData]
    start.origin shouldBe 2L; start.destination shouldBe 1L
    result.state.skippedActivities shouldBe List(shop, work)
    f.reports.filter(_._2 == "disruption_activity_removed").map(_._1("response")) shouldBe Seq("ReturnToOrigin", "ReturnToOrigin")
    result.state.originalPlan shouldBe f.state.originalPlan
    result.state.cursor.executed shouldBe f.state.cursor.executed
  }
  it should "skip shopping and travel to the next activity rather than teleporting there" in {
    val f = new Fixture(JourneyResponse.SkipActivity)
    val result = f.handle().asInstanceOf[PlanStepResult.LegStarted]
    f.sent.last.asInstanceOf[StartTripData].destination shouldBe 4L
    result.state.skippedActivities shouldBe List(shop)
    f.reports.filter(_._2 == "disruption_activity_removed").map(_._1("response")) shouldBe Seq("SkipActivity")
    result.state.completedTrips shouldBe 0
  }
  it should "wait after no route and resume from a checkpoint without advancing the plan" in {
    val f = new Fixture()
    val waiting = f.handle("disruption_no_route").asInstanceOf[PlanStepResult.Awaiting]
    waiting.wakeTick shouldBe 90L
    f.sent shouldBe empty
    val restored = JsonUtil.fromJson[PersonState](JsonUtil.toJson(waiting.state))
    f.manager.resumeDisruptedJourney(restored, 89) shouldBe PlanStepResult.Awaiting(restored, 90)
    f.manager.resumeDisruptedJourney(restored, 90) shouldBe a[PlanStepResult.LegStarted]
    f.sent.last.asInstanceOf[StartTripData].origin shouldBe 2L
    f.sent.last.asInstanceOf[StartTripData].avoidLinks shouldBe empty
    restored.interruptedJourneys.head.distance shouldBe 100.0
    val intervals = f.reports.filter(_._2 == "disruption_wait_interval")
    intervals.size shouldBe 1
    intervals.head._1("duration_ticks") shouldBe 60L
    intervals.head._1("scope") shouldBe "recovery"
  }
  it should "turn continue into waiting when admission is prohibited" in {
    new Fixture(JourneyResponse.Continue).handle("disruption_entry_denied") shouldBe a[PlanStepResult.Awaiting]
  }
  it should "retain partial distance until the replacement journey genuinely arrives" in {
    val f = new Fixture()
    val resumed = f.handle().asInstanceOf[PlanStepResult.LegStarted].state
    val arrival = f.completion("reached_destination", 3).copy(distanceTraveled = 200, disruptionObservations = Nil)
    val result = f.manager.handleVehicleTripCompleted(resumed, arrival, 60).asInstanceOf[PlanStepResult.Awaiting]
    result.state.totalDistanceTraveled shouldBe 325.0
    result.state.completedTrips shouldBe 1
    result.state.cursor.executed.last shouldBe shop
  }
  it should "skip across unresolved future travel decisions without executing them" in {
    val f = new Fixture(JourneyResponse.SkipActivity)
    val state = f.state.copy(cursor = f.state.cursor.copy(remaining = RemainingQueue(List(shop,
      PendingDecision(ModeDecisionRequest(Set(ConcreteMode.Car), "travel-time")), work))))
    val result = f.manager.handleVehicleTripCompleted(state, f.completion(), 30).asInstanceOf[PlanStepResult.LegStarted]
    f.sent.last.asInstanceOf[StartTripData].destination shouldBe 4L
    result.state.skippedActivities shouldBe List(shop)
    result.state.totalDistanceTraveled shouldBe 125.0
    result.state.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 0.0
  }
  it should "wait when there is no successor activity to skip to" in {
    val f = new Fixture(JourneyResponse.SkipActivity)
    val state = f.state.copy(cursor = f.state.cursor.copy(remaining = RemainingQueue(List(shop))))
    val result = f.manager.handleVehicleTripCompleted(state, f.completion(), 30).asInstanceOf[PlanStepResult.Awaiting]
    result.state.currentPhysicalNodeId shouldBe Some(2L)
    result.state.skippedActivities shouldBe empty
    f.sent shouldBe empty
  }

}
