package org.interscity.htc
package model.mobility.support.person

import core.types.Tick
import core.metrics.model.hybrid.PersonMetrics
import model.mobility.decision.{DecisionContext, ModeDecisionEngine, ModeDecisionEngineRegistry, NoViableJourney, ScenarioValidationContext}
import model.mobility.entity.event.data.person.TripCompletedData
import model.mobility.entity.state.plan.*
import model.mobility.entity.state.{PersonState, TripExecutionState}

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.util.json
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.BeforeAndAfterEach
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

/** Integration coverage for [[PersonPlanManager]] — the orchestration that replaced the
  * pre-redesign `PersonTripManager`/`PersonModeChoiceHandler`/`PersonActivityManager`.
  *
  * Deliberately exercises the manager directly (no `Person` actor, no Pekko `TestKit`) per this
  * repo's testing convention: handlers are stateless, lambda-injected classes with no Pekko
  * dependency, so plain ScalaTest can inject route lengths without loading the process-wide map.
  */
class PersonPlanManagerSpec extends AnyFlatSpec with Matchers with BeforeAndAfterEach {

  private val sentMessages = mutable.Buffer.empty[(Long, String, Any, String, Any)]
  private val reports = mutable.Buffer.empty[(Map[String, Any], String)]

  private def resetCapture(): Unit = {
    sentMessages.clear()
    reports.clear()
  }

  override def beforeEach(): Unit = resetCapture()

  private val noop: String => Unit = _ => ()

  private def newManager(personId: String = "1", deferDecisions: Boolean = false,
    linkLengths: Map[Long, Double] = Map.empty): PersonPlanManager = {
    val metricsReporter = new PersonMetricsReporter(personId, (m, l) => reports += ((m, l)), noop)
    val walkingHandler = new PersonWalkingTripHandler(personId, (m, l) => reports += ((m, l)), noop, noop,
      linkLengthFn = linkLengths.get)
    val ptHandler = new PersonPTTripHandler(
      personId,
      (m, l) => reports += ((m, l)),
      (e, s, d, t, a) => sentMessages += ((e, s, d, t, a)),
      noop
    )
    val privateVehicleHandler = new PersonPrivateVehicleTripHandler(
      personId,
      (e, s, d, t, a) => sentMessages += ((e, s, d, t, a)),
      noop
    )
    new PersonPlanManager(
      personId = personId,
      walkingHandler = walkingHandler,
      ptHandler = ptHandler,
      privateVehicleHandler = privateVehicleHandler,
      metricsReporter = metricsReporter,
      reportFn = (m, l) => reports += ((m, l)),
      sendMessageFn = (e, s, d, t, a) => sentMessages += ((e, s, d, t, a)),
      logDebug = noop,
      logWarn = noop,
      deferDecisionsFn = () => deferDecisions
    )
  }

  private def stateWithPlan(plan: List[PlanElement], ptWaitTimeoutTicks: Long = 50L, ownedVehicles: Map[String, Identify] = Map.empty): PersonState =
    PersonState(
      cursor = PlanCursor(executed = Nil, remaining = RemainingQueue(plan)),
      originalPlan = plan,
      ownedVehicles = ownedVehicles,
      ptWaitTimeoutTicks = ptWaitTimeoutTicks
    )

  "Walking distance" should "preserve access, transfer, ride and egress distances across checkpoint restoration" in {
    val manager = newManager(linkLengths = Map(11L -> 140.0, 12L -> 280.0, 13L -> 70.0))
    def walk(from: Long, to: Long, link: Long) = WalkLeg(from, to, Some(List(link -> to)))
    def transit(mode: ConcreteMode, from: Long, to: Long) =
      TransitLeg(mode, "L1", StopRef(801L, "stop", from), StopRef(802L, "stop", to))
    val plan = List(Activity("home", 1L, AtTick(10)), walk(1, 2, 11),
      transit(ConcreteMode.Bus, 2, 3), walk(3, 4, 12), transit(ConcreteMode.Subway, 4, 5),
      walk(5, 6, 13), Activity("work", 6L, AtTick(1000)))
    val home = manager.step(stateWithPlan(plan), 0).asInstanceOf[PlanStepResult.Awaiting].state
    val access = manager.step(home, 10).asInstanceOf[PlanStepResult.LegStarted].state
    val restored = JsonUtil.fromJson[PersonState](json.JsonUtil.toJson(access))
    // Arrival consumes the checkpointed measurement even when live map data is unavailable.
    val bus = newManager().continueAfterWalkArrival(restored, 110).asInstanceOf[PlanStepResult.LegStarted].state
    bus.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 140.0
    def alight(state: PersonState, mode: ConcreteMode, node: Long, tick: Long, baseline: Double, end: Double): PersonState = {
      val traveling = state.tripExecution.asInstanceOf[TripExecutionState.Traveling]
      val boarded = state.copy(tripExecution = traveling.copy(ptWait = traveling.ptWait.map(_.copy(
        boardedVehicleId = Some(16L), boardedVehicleClassType = Some(s"mobility.actor.$mode"),
        boardingDistance = Some(baseline), boardingTick = Some(traveling.legStartTick + 1)))))
      val data = if (mode == ConcreteMode.Bus)
        model.mobility.entity.event.data.bus.BusRequestUnloadPassengerData(node, null, end)
      else model.mobility.entity.event.data.subway.SubwayRequestUnloadPassengerData(node, null, end)
      val event = core.entity.event.ActorInteractionEvent(tick, 0L, 16L, "", "", s"mobility.actor.$mode", data = data, resourceId = "")
      manager.handlePTUnloadRequest(event, node, mode, boarded, tick).get match {
        case PlanStepResult.LegStarted(s, _) => s
        case PlanStepResult.Awaiting(s, _) => s
        case other => fail(s"Unexpected result $other")
      }
    }
    val transfer = alight(bus, ConcreteMode.Bus, 3, 160, 2000, 2400)
    transfer.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 540.0
    val subway = manager.continueAfterWalkArrival(transfer, 360).asInstanceOf[PlanStepResult.LegStarted].state
    val egress = alight(subway, ConcreteMode.Subway, 5, 450, 20000, 20700)
    egress.totalDistanceTraveled shouldBe 0.0
    egress.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 1520.0
    val arrived = manager.continueAfterWalkArrival(egress, 500).asInstanceOf[PlanStepResult.Awaiting].state
    arrived.totalDistanceTraveled shouldBe 1590.0
    arrived.completedTrips shouldBe 1
    reports.filter(_._2 == "person_walking_completed").map(_._1("distance")) shouldBe Seq(140.0, 280.0, 70.0)
  }

  it should "ignore early or duplicate wakes and leave unfinished walking distance uncredited" in {
    val manager = newManager(linkLengths = Map(11L -> 140.0, 12L -> 280.0))
    val plan = List(Activity("home", 1L, AtTick(10)), WalkLeg(1, 2, Some(List(11L -> 2L))),
      WalkLeg(2, 3, Some(List(12L -> 3L))), Activity("work", 3L, AtTick(1000)))
    val home = manager.step(stateWithPlan(plan), 0).asInstanceOf[PlanStepResult.Awaiting].state
    val first = manager.step(home, 10).asInstanceOf[PlanStepResult.LegStarted].state
    manager.continueAfterWalkArrival(first, 109) shouldBe PlanStepResult.LegStarted(first, Some(110L))
    val second = manager.continueAfterWalkArrival(first, 110).asInstanceOf[PlanStepResult.LegStarted].state
    manager.continueAfterWalkArrival(second, 110) shouldBe PlanStepResult.LegStarted(second, Some(310L))
    second.totalDistanceTraveled shouldBe 0.0
    second.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 140.0
    reports.count(_._2 == "person_walking_completed") shouldBe 1
    val arrived = manager.continueAfterWalkArrival(second, 310).asInstanceOf[PlanStepResult.Awaiting].state
    arrived.totalDistanceTraveled shouldBe 420.0
    arrived.completedTrips shouldBe 1
    manager.continueAfterWalkArrival(arrived, 310) shouldBe PlanStepResult.LegStarted(arrived, None)
    reports.count(_._2 == "person_walking_completed") shouldBe 2
  }

  it should "flush a completed terminal walk even when truncation removed its destination activity" in {
    val manager = newManager(linkLengths = Map(11L -> 140.0))
    val plan = List(Activity("home", 1L, AtTick(10)), WalkLeg(1, 2, Some(List(11L -> 2L))))
    val home = manager.step(stateWithPlan(plan), 0).asInstanceOf[PlanStepResult.Awaiting].state
    val walking = manager.step(home, 10).asInstanceOf[PlanStepResult.LegStarted].state
    val finished = manager.continueAfterWalkArrival(walking, 110).asInstanceOf[PlanStepResult.Finished].state
    finished.totalDistanceTraveled shouldBe 140.0
    finished.completedTrips shouldBe 1
    finished.isScheduleComplete shouldBe true
    val repeated = manager.step(finished, 111).asInstanceOf[PlanStepResult.Finished].state
    repeated.totalDistanceTraveled shouldBe 140.0
    repeated.completedTrips shouldBe 1
  }

  it should "flush a terminal private vehicle completion once into schedule totals" in {
    val manager = newManager()
    val vehicle = Identify(id = 501L, classType = "mobility.actor.Car")
    val leg = PrivateVehicleLeg(ConcreteMode.Car, vehicle)
    val traveling = PersonState(cursor = PlanCursor(List(leg), RemainingQueue(Nil)),
      completedTrips = 1, totalDistanceTraveled = 50,
      tripExecution = TripExecutionState.Traveling(1, "1:trip:2", 10, accumulatedDistance = 25))
    val data = TripCompletedData(501, 1, 200, 20, 2, 30, "reached_destination")
    val finished = manager.handleVehicleTripCompleted(traveling, data, 30).asInstanceOf[PlanStepResult.Finished].state
    finished.totalDistanceTraveled shouldBe 275.0
    finished.completedTrips shouldBe 2
    finished.tripExecution shouldBe TripExecutionState.Idle
  }

  it should "retain only completed distance when the next walking route fails" in {
    val manager = newManager(linkLengths = Map(11L -> 140.0))
    val plan = List(Activity("home", 1L, AtTick(10)), WalkLeg(1, 2, Some(List(11L -> 2L))),
      WalkLeg(2, 3, Some(List(12L -> 3L))), Activity("work", 3L, AtTick(1000)))
    val home = manager.step(stateWithPlan(plan), 0).asInstanceOf[PlanStepResult.Awaiting].state
    val walking = manager.step(home, 10).asInstanceOf[PlanStepResult.LegStarted].state
    val aborted = manager.continueAfterWalkArrival(walking, 110).asInstanceOf[PlanStepResult.Awaiting].state
    aborted.totalDistanceTraveled shouldBe 140.0
    aborted.completedTrips shouldBe 0
    aborted.tripExecution shouldBe TripExecutionState.Idle
    reports.count(_._2 == "person_trip_aborted") shouldBe 1
  }

  it should "retain an access walk through both successful and failed PT timeout replans" in {
    val manager = newManager(linkLengths = Map(11L -> 140.0, 12L -> 280.0))
    val plan = List(Activity("home", 1L, AtTick(10)), WalkLeg(1, 2, Some(List(11L -> 2L))),
      TransitLeg(ConcreteMode.Bus, "L1", StopRef(801L, "stop", 2L), StopRef(802L, "stop", 3L)),
      Activity("work", 3L, AtTick(1000)))
    val home = manager.step(stateWithPlan(plan), 0).asInstanceOf[PlanStepResult.Awaiting].state
    val walk = manager.step(home, 10).asInstanceOf[PlanStepResult.LegStarted].state
    val waiting = manager.continueAfterWalkArrival(walk, 110).asInstanceOf[PlanStepResult.LegStarted].state
    val failed = manager.replanAfterPTTimeout(waiting, 160, Some(Left(NoViableJourney("no service"))))
      .asInstanceOf[PlanStepResult.Awaiting].state
    failed.totalDistanceTraveled shouldBe 140.0
    failed.completedTrips shouldBe 0
    val replanned = manager.replanAfterPTTimeout(waiting, 160,
      Some(Right(List(WalkLeg(2, 3, Some(List(12L -> 3L))))))).asInstanceOf[PlanStepResult.LegStarted].state
    val arrived = manager.continueAfterWalkArrival(replanned, 360).asInstanceOf[PlanStepResult.Awaiting].state
    arrived.totalDistanceTraveled shouldBe 420.0
    arrived.completedTrips shouldBe 1
  }

  for (mode <- Seq(ConcreteMode.Bus, ConcreteMode.Subway)) {
    "PT ride distance" should s"use a checkpointed boarding baseline for $mode and ignore another vehicle" in {
      val leg = TransitLeg(mode, "L1", StopRef(801L, "stop", 1L), StopRef(802L, "stop", 3L))
      val manager = newManager()
      val plan = List(Activity("home", 1L, AtTick(10L)), leg, Activity("work", 3L, AtTick(500L)))
      val first = manager.step(stateWithPlan(plan), 0L).asInstanceOf[PlanStepResult.Awaiting].state
      val waiting = manager.step(first, 10L).asInstanceOf[PlanStepResult.LegStarted].state
      val traveling = waiting.tripExecution.asInstanceOf[TripExecutionState.Traveling]
      val boarded = waiting.copy(tripExecution = traveling.copy(ptWait = traveling.ptWait.map(_.copy(
        boardedVehicleId = Some(16L), boardedVehicleClassType = Some(s"mobility.actor.$mode"),
        boardingDistance = Some(1200.0), boardingTick = Some(20L)))))
      val restored = json.JsonUtil.fromJson[PersonState](json.JsonUtil.toJson(boarded))
      def request(vehicle: Long, distance: Double, classType: String = s"mobility.actor.$mode"): core.entity.event.ActorInteractionEvent = {
        val data = if (mode == ConcreteMode.Bus)
          model.mobility.entity.event.data.bus.BusRequestUnloadPassengerData(3L, null, distance)
        else model.mobility.entity.event.data.subway.SubwayRequestUnloadPassengerData(3L, null, distance)
        core.entity.event.ActorInteractionEvent(100L, 0L, vehicle, "", "", classType, data = data, resourceId = "")
      }
      manager.handlePTUnloadRequest(request(99L, 1600.0), 3L, mode, restored, 100L) shouldBe None
      manager.handlePTUnloadRequest(request(16L, 1600.0, "other.Model"), 3L, mode, restored, 100L) shouldBe None
      val result = manager.handlePTUnloadRequest(request(16L, 1600.0), 3L, mode, restored, 100L).get
        .asInstanceOf[PlanStepResult.Awaiting].state
      result.totalDistanceTraveled shouldBe 400.0
      result.completedTrips shouldBe 1
      reports.find(_._2 == "person_pt_trip_completed").get._1("distance_traveled") shouldBe 400.0
      intercept[IllegalArgumentException] {
        manager.handlePTUnloadRequest(request(16L, 1000.0), 3L, mode, restored, 100L)
      }.getMessage should include ("odometer moved backwards")
    }
  }

  // ---------------------------------------------------------------------------------------------
  // (a) A full day: a fixed (already-resolved) private-vehicle leg, an activity, then a
  //     PendingDecision resolved dynamically into a walk leg, ending at a final activity.
  // ---------------------------------------------------------------------------------------------

  "PersonPlanManager" should "run a full day: fixed car leg -> activity -> dynamically-resolved walk leg -> activity -> ScheduleComplete" in {
    val testEngineId = "test-walk-engine-a"
    ModeDecisionEngineRegistry.register(testEngineId, new ModeDecisionEngine {
      override val id: String = testEngineId
      override def validateForScenario(ctx: ScenarioValidationContext): Either[model.mobility.decision.EngineUnavailable, Unit] = Right(())
      override def decide(
        originNodeId: Long,
        destinationNodeId: Long,
        request: ModeDecisionRequest,
        ctx: DecisionContext
      ): Either[NoViableJourney, List[AtomicLeg]] =
        Right(List(WalkLeg(originNodeId, destinationNodeId, precomputedRoute = Some(Nil))))
    })

    val vehicle = Identify(id = 501L, classType = "mobility.actor.Car")
    val plan: List[PlanElement] = List(
      Activity("home", 1L, AtTick(100)),
      PrivateVehicleLeg(ConcreteMode.Car, vehicle),
      Activity("work", 2L, AtTick(500)),
      PendingDecision(ModeDecisionRequest(allowedModes = Set(ConcreteMode.Walk), strategyId = testEngineId)),
      Activity("home", 3L, AtTick(900))
    )
    val manager = newManager()
    val state0 = stateWithPlan(plan, ownedVehicles = Map("car" -> vehicle))

    // Advance into the first Activity.
    val PlanStepResult.Awaiting(state1, wake1) = manager.step(state0, currentTick = 0): @unchecked
    wake1 shouldBe 100L
    state1.cursor.executed shouldBe List(Activity("home", 1L, AtTick(100)))

    // Departure: start the fixed car leg.
    val PlanStepResult.LegStarted(state2, nextTick2) = manager.step(state1, currentTick = 100): @unchecked
    nextTick2 shouldBe None // vehicle-controlled timing
    state2.tripExecution shouldBe a[TripExecutionState.Traveling]
    sentMessages.exists { case (id, _, _, eventType, _) => id == 501L && eventType == "StartTrip" } shouldBe true

    // Vehicle reports trip completion with real distance traveled.
    val completed = TripCompletedData(
      vehicleId = 501L,
      personId = 1L,
      distanceTraveled = 1234.0,
      travelTime = 50L,
      finalNode = 2L,
      completionTick = 150L,
      completionReason = "reached_destination"
    )
    val PlanStepResult.Awaiting(state3, wake3) = manager.handleVehicleTripCompleted(state2, completed, currentTick = 150): @unchecked
    wake3 shouldBe 500L
    state3.completedTrips shouldBe 1
    state3.totalDistanceTraveled shouldBe 1234.0
    state3.tripExecution shouldBe TripExecutionState.Idle

    // Departure at the second activity resolves the PendingDecision via the registered engine.
    val PlanStepResult.LegStarted(state4, nextTick4) = manager.step(state3, currentTick = 500): @unchecked
    nextTick4 shouldBe Some(500L) // zero-distance precomputed walk arrives instantly
    state4.cursor.executed.exists {
      case WalkLeg(2L, 3L, _, _) => true
      case _                      => false
    } shouldBe true
    val choices = reports.collect { case (data, "person_mode_choice_resolved") => data }
    choices.map(_("resolved_mode")) shouldBe Seq("walk")
    choices.head("source") shouldBe "dynamic"
    choices.head("strategy_id") shouldBe testEngineId

    // Walk arrival advances to the final activity.
    val PlanStepResult.Awaiting(state5, wake5) = manager.continueAfterWalkArrival(state4, currentTick = 500): @unchecked
    wake5 shouldBe 900L
    state5.completedTrips shouldBe 2

    // End of day.
    val finished = manager.step(state5, currentTick = 900)
    finished shouldBe a[PlanStepResult.Finished]
    finished.asInstanceOf[PlanStepResult.Finished].state.isScheduleComplete shouldBe true
  }

  // ---------------------------------------------------------------------------------------------
  // (b) PT wait timeout triggers a replan that reaches the same destination — the trip is not
  //     silently dropped.
  // ---------------------------------------------------------------------------------------------

  it should "replan (not drop) a trip when a PT wait times out, reaching the same destination via a walk leg" in {
    val testEngineId = "test-pt-engine-b"
    var decideCallCount = 0
    ModeDecisionEngineRegistry.register(testEngineId, new ModeDecisionEngine {
      override val id: String = testEngineId
      override def validateForScenario(ctx: ScenarioValidationContext): Either[model.mobility.decision.EngineUnavailable, Unit] = Right(())
      override def decide(
        originNodeId: Long,
        destinationNodeId: Long,
        request: ModeDecisionRequest,
        ctx: DecisionContext
      ): Either[NoViableJourney, List[AtomicLeg]] = {
        decideCallCount += 1
        if (decideCallCount == 1)
          Right(List(TransitLeg(
            ConcreteMode.Bus,
            "L1",
            boardingStop = StopRef(801L, "mobility.actor.BusStop", originNodeId),
            alightingStop = StopRef(802L, "mobility.actor.BusStop", destinationNodeId)
          )))
        else
          Right(List(WalkLeg(originNodeId, destinationNodeId, precomputedRoute = Some(Nil))))
      }
    })

    val plan: List[PlanElement] = List(
      Activity("home", 1L, AtTick(10)),
      PendingDecision(ModeDecisionRequest(allowedModes = Set(ConcreteMode.Bus, ConcreteMode.Walk), strategyId = testEngineId)),
      Activity("work", 5L, AtTick(1000))
    )
    val manager = newManager()
    val state0 = stateWithPlan(plan, ptWaitTimeoutTicks = 50L)

    val PlanStepResult.Awaiting(state1, wake1) = manager.step(state0, currentTick = 0): @unchecked
    wake1 shouldBe 10L

    // Departure resolves the PendingDecision into a bus leg and registers at the stop.
    val PlanStepResult.LegStarted(state2, nextTick2) = manager.step(state1, currentTick = 10): @unchecked
    nextTick2 shouldBe Some(60L) // 10 + ptWaitTimeoutTicks
    val traveling2 = state2.tripExecution.asInstanceOf[TripExecutionState.Traveling]
    traveling2.ptWait.map(_.alightingNodeId) shouldBe Some(5L)
    traveling2.replanStrategyId shouldBe testEngineId
    sentMessages.exists { case (id, _, _, eventType, _) => id == 801L && eventType == "RegisterPassenger" } shouldBe true

    // The bus never arrives: timeout fires, triggers a replan to a walk leg reaching the same
    // destination — proving the rest of the trip survives rather than being silently skipped.
    val changes = PersonMetrics.personModeChoiceChanged.labels("bus", "walk", "pt_timeout_replan")
    val changesBefore = changes.get()
    val PlanStepResult.LegStarted(state3, nextTick3) = manager.replanAfterPTTimeout(state2, currentTick = 60): @unchecked
    changes.get() shouldBe changesBefore + 1.0
    val choices = reports.collect { case (data, "person_mode_choice_resolved") => data }
    choices.map(_("resolved_mode")) shouldBe Seq("bus", "walk")
    choices.last("requested_mode") shouldBe "bus"
    choices.last("source") shouldBe "pt_timeout_replan"
    nextTick3 shouldBe Some(60L)
    decideCallCount shouldBe 2
    state3.cursor.executed.exists {
      case WalkLeg(1L, 5L, _, _) => true
      case _                      => false
    } shouldBe true
    state3.tripExecution.asInstanceOf[TripExecutionState.Traveling].ptWait shouldBe None

    // Walk arrival reaches the originally intended activity — the trip was rerouted, not lost.
    val PlanStepResult.Awaiting(state4, wake4) = manager.continueAfterWalkArrival(state3, currentTick = 60): @unchecked
    wake4 shouldBe 1000L
    state4.completedTrips shouldBe 1
    state4.cursor.executed.last shouldBe Activity("work", 5L, AtTick(1000))
  }

  // ---------------------------------------------------------------------------------------------
  // (c) ScheduleComplete at the end of the day.
  // ---------------------------------------------------------------------------------------------

  it should "report ScheduleComplete once the plan cursor has nothing left to run" in {
    val manager = newManager()
    val plan: List[PlanElement] = List(Activity("home", 1L, AtTick(5)))
    val state0 = stateWithPlan(plan)

    val PlanStepResult.Awaiting(state1, wake1) = manager.step(state0, currentTick = 0): @unchecked
    wake1 shouldBe 5L

    val result = manager.step(state1, currentTick = 5)
    result shouldBe a[PlanStepResult.Finished]
    val finishedState = result.asInstanceOf[PlanStepResult.Finished].state
    finishedState.isScheduleComplete shouldBe true
    finishedState.tripExecution shouldBe TripExecutionState.Idle
  }

  it should "abort just the trip and resume at the next activity when a PendingDecision has no viable journey" in {
    val testEngineId = "test-no-viable-engine"
    ModeDecisionEngineRegistry.register(testEngineId, new ModeDecisionEngine {
      override val id: String = testEngineId
      override def validateForScenario(ctx: ScenarioValidationContext): Either[model.mobility.decision.EngineUnavailable, Unit] = Right(())
      override def decide(
        originNodeId: Long,
        destinationNodeId: Long,
        request: ModeDecisionRequest,
        ctx: DecisionContext
      ): Either[NoViableJourney, List[AtomicLeg]] = Left(NoViableJourney("no candidate available"))
    })

    val plan: List[PlanElement] = List(
      Activity("home", 1L, AtTick(10)),
      PendingDecision(ModeDecisionRequest(allowedModes = Set(ConcreteMode.Walk), strategyId = testEngineId)),
      Activity("work", 2L, AtTick(500))
    )
    val manager = newManager()
    val state0 = stateWithPlan(plan)

    val PlanStepResult.Awaiting(state1, _) = manager.step(state0, currentTick = 0): @unchecked
    val result = manager.step(state1, currentTick = 10)

    val awaiting = result.asInstanceOf[PlanStepResult.Awaiting]
    awaiting.wakeTick shouldBe 500L
    awaiting.state.cursor.executed.last shouldBe Activity("work", 2L, AtTick(500))
    awaiting.state.tripExecution shouldBe TripExecutionState.Idle
    reports.exists { case (_, label) => label == "person_trip_aborted" } shouldBe true
    reports.exists { case (_, label) => label == "person_mode_choice_resolved" } shouldBe false
  }

  it should "defer a pending decision to the routing LP and apply exactly the supplied reply" in {
    val engineId = "test-deferred-engine"
    var localCalls = 0
    ModeDecisionEngineRegistry.register(engineId, new ModeDecisionEngine {
      override val id: String = engineId
      override def validateForScenario(ctx: ScenarioValidationContext) = Right(())
      override def decide(originNodeId: Long, destinationNodeId: Long, request: ModeDecisionRequest,
        ctx: DecisionContext) = {
        localCalls += 1
        Left(NoViableJourney("must execute in routing service"))
      }
    })
    val plan: List[PlanElement] = List(
      Activity("home", 1L, AtTick(10)),
      PendingDecision(ModeDecisionRequest(Set(ConcreteMode.Walk), engineId)),
      Activity("work", 2L, AtTick(100))
    )
    val manager = newManager(deferDecisions = true)
    val PlanStepResult.Awaiting(atHome, _) = manager.step(stateWithPlan(plan), 0L): @unchecked
    val requested = manager.step(atHome, 10L).asInstanceOf[PlanStepResult.DecisionRequested]

    requested.query.originNodeId shouldBe 1L
    requested.query.destinationNodeId shouldBe 2L
    requested.kind shouldBe PersonDecisionKind.PendingPlan
    localCalls shouldBe 0
    reports.exists { case (_, label) => label == "person_mode_choice_resolved" } shouldBe false

    val completed = manager.completeRoutingDecision(
      requested.state,
      10L,
      requested.kind,
      Right(List(WalkLeg(1L, 2L, precomputedRoute = Some(Nil))))
    )
    completed shouldBe a[PlanStepResult.LegStarted]
    localCalls shouldBe 0
    reports.count(_._2 == "person_mode_choice_resolved") shouldBe 1
  }

  it should "publish one bus choice for a deferred walk-bus-walk itinerary, without inventing a mode change" in {
    val plan: List[PlanElement] = List(
      Activity("home", 1L, AtTick(10)),
      PendingDecision(ModeDecisionRequest(Set(ConcreteMode.Walk, ConcreteMode.Bus), "travel-time")),
      Activity("work", 4L, AtTick(100))
    )
    val manager = newManager(deferDecisions = true)
    val atHome = manager.step(stateWithPlan(plan), 0L).asInstanceOf[PlanStepResult.Awaiting].state
    val requested = manager.step(atHome, 10L).asInstanceOf[PlanStepResult.DecisionRequested]
    val busChoices = PersonMetrics.personModeChoiceResolved.labels("auto", "bus", "dynamic")
    val walkChoices = PersonMetrics.personModeChoiceResolved.labels("auto", "walk", "dynamic")
    val changes = PersonMetrics.personModeChoiceChanged.labels("auto", "bus", "dynamic")
    val before = (busChoices.get(), walkChoices.get(), changes.get())
    val legs = List(
      WalkLeg(1L, 2L, Some(Nil)),
      TransitLeg(ConcreteMode.Bus, "L1", StopRef(801L, "bus", 2L), StopRef(802L, "bus", 3L)),
      WalkLeg(3L, 4L, Some(Nil))
    )
    val access = manager.completeRoutingDecision(requested.state, 10L, requested.kind, Right(legs))
      .asInstanceOf[PlanStepResult.LegStarted]
    manager.continueAfterWalkArrival(access.state, 10L)

    busChoices.get() shouldBe before._1 + 1.0
    walkChoices.get() shouldBe before._2
    changes.get() shouldBe before._3
    val choices = reports.collect { case (data, "person_mode_choice_resolved") => data }
    choices.size shouldBe 1
    choices.head("resolved_mode") shouldBe "bus"
    choices.head("origin_node_id") shouldBe 1L
    choices.head("destination_node_id") shouldBe 4L
  }
  "Railway closure recovery" should "reply before replanning and use the next permitted station as the actual origin" in {
    val leg = TransitLeg(ConcreteMode.Subway, "A", StopRef(101, "mobility.actor.SubwayStation", 1),
      StopRef(102, "mobility.actor.SubwayStation", 3))
    val manager = newManager(deferDecisions = true)
    val traveling = TripExecutionState.Traveling(physicalNodeId = 1, tripId = "1:trip:1", legStartTick = 10,
      ptWait = Some(model.mobility.entity.state.PTWaitState(10, 1000, 3, "A", boardedVehicleId = Some(16),
        boardedVehicleClassType = Some("mobility.actor.Subway"), boardingDistance = Some(1000.0), boardingTick = Some(20))))
    val state = PersonState(cursor = PlanCursor(List(leg), RemainingQueue(List(Activity("work", 9, AtTick(1000))))),
      tripExecution = traveling)
    def request(node: Long, allowed: Boolean, distance: Double) = core.entity.event.ActorInteractionEvent(100, 0, 16,
      "mobility.actor.Subway", "16", "mobility.actor.Subway", data =
        model.mobility.entity.event.data.subway.SubwayRequestUnloadPassengerData(node, null, distance, allowed), resourceId = "test")
    val denied = manager.handlePTUnloadRequest(request(3, false, 1500), 3, ConcreteMode.Subway, state, 100).get
      .asInstanceOf[PlanStepResult.LegStarted]
    denied.nextTick shouldBe None
    val onboard = denied.state.tripExecution.asInstanceOf[TripExecutionState.Traveling]
    onboard.physicalNodeId shouldBe 1L
    onboard.ptWait.get.alightingDenied shouldBe true
    onboard.ptWait.get.boardedVehicleId shouldBe Some(16L)
    denied.state.completedTrips shouldBe 0
    sentMessages.last._3 shouldBe model.mobility.entity.event.data.subway.SubwayUnloadPassengerData(false)
    reports.count(_._2 == "person_pt_trip_completed") shouldBe 0
    val restored = JsonUtil.fromJson[PersonState](JsonUtil.toJson(denied.state))
    val stillOnboard = manager.handlePTUnloadRequest(request(4, false, 1800), 4, ConcreteMode.Subway, restored, 110).get
      .asInstanceOf[PlanStepResult.LegStarted]
    stillOnboard.nextTick shouldBe None
    stillOnboard.state.tripExecution.asInstanceOf[TripExecutionState.Traveling].ptWait.get.boardedVehicleId shouldBe Some(16L)
    val recovered = manager.handlePTUnloadRequest(request(5, true, 2200), 5, ConcreteMode.Subway, restored, 120).get
      .asInstanceOf[PlanStepResult.DecisionRequested]
    sentMessages.last._3 shouldBe model.mobility.entity.event.data.subway.SubwayUnloadPassengerData(true)
    recovered.query.originNodeId shouldBe 5L
    recovered.query.destinationNodeId shouldBe 9L
    recovered.state.completedTrips shouldBe 0
    recovered.state.tripExecution.asInstanceOf[TripExecutionState.Traveling].accumulatedDistance shouldBe 1200.0
  }

}
