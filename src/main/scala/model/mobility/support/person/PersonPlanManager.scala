package org.interscity.htc
package model.mobility.support.person

import core.actor.trace.TimeWarpTrace
import core.entity.event.ActorInteractionEvent
import core.types.Tick
import model.mobility.decision.{ DecisionContext, ModeDecisionEngineRegistry, NoViableJourney }
import model.mobility.entity.event.data.bus.PTLineNotOperationalData
import model.mobility.entity.event.data.person.{ PersonScheduleCompleteData, TripCompletedData }
import model.mobility.entity.state.{ PTWaitState, PersonState, TripExecutionState }
import model.mobility.entity.state.plan._
import model.mobility.entity.event.data.routing.ModeDecisionQueryData
import org.interscity.htc.core.enumeration.CreationTypeEnum.LoadBalancedDistributed
import org.interscity.htc.core.metrics.model.hybrid.GPSMetrics

/** Orchestrates a person's plan execution: walks [[PlanCursor]] one [[PlanElement]] at a time,
  * dispatching each [[Activity]]/[[AtomicLeg]] to the right handler and resolving
  * [[PendingDecision]]s via `model.mobility.decision.ModeDecisionEngine`.
  *
  * Replaces the pre-redesign `PersonTripManager` + `PersonModeChoiceHandler` +
  * `PersonActivityManager` (their responsibilities are now unified around a single plan cursor
  * instead of a `dailySchedule`/`currentActivityIndex` pair plus ~15 loose trip-tracking fields —
  * see `PersonState`/`TripExecutionState` docs).
  *
  * All decision points not fully specified by the phase brief are documented at the point they're
  * made below (search for "Documented default").
  *
  * @param personId Person actor ID
  * @param walkingHandler Walking leg handler
  * @param ptHandler Public transport leg handler
  * @param privateVehicleHandler Private vehicle leg handler
  * @param metricsReporter Metrics reporter
  * @param reportFn Reporting function for events
  * @param logDebug Debug logging function
  * @param logWarn Warning logging function
  */
class PersonPlanManager(
  personId: String,
  walkingHandler: PersonWalkingTripHandler,
  ptHandler: PersonPTTripHandler,
  privateVehicleHandler: PersonPrivateVehicleTripHandler,
  metricsReporter: PersonMetricsReporter,
  reportFn: (Map[String, Any], String) => Unit,
  sendMessageFn: (Long, String, Any, String, Any) => Unit,
  logDebug: String => Unit,
  logWarn: String => Unit,
  deferDecisionsFn: () => Boolean = () => false
) {

  import PlanStepResult._

  /** Documented default: the engine consulted to replan a leg that was never behind a
    * [[PendingDecision]] in the first place (a "fixed" leg already concrete in the original plan)
    * and therefore has no `strategyId`/`allowedModes` of its own to fall back on if its PT portion
    * times out. `"travel-time"` is picked because it is the only one of the three built-in engines
    * that evaluates every mode (see `TravelTimeEngine`'s doc) — the most permissive reasonable
    * default for a situation the original plan never anticipated.
    */
  private val DefaultReplanStrategyId: String = "travel-time"
  private val DefaultReplanAllowedModes: Set[ConcreteMode] = ConcreteMode.values.toSet

  private def nextTripId(state: PersonState): String =
    if (state.interruptedJourneys.isEmpty) s"$personId:trip:${state.completedTrips + 1}"
    else s"$personId:trip:${state.completedTrips + 1}:interrupted:${state.interruptedJourneys.size}"

  private def physicalNodeIdBefore(state: PersonState): Long =
    state.currentPhysicalNodeId.getOrElse {
      logWarn(s"$personId has no resolvable physical node (empty plan?) — using sentinel origin 0")
      0L
    }

  /** Looks (without consuming) for the next [[Activity]] at the head of `remaining` — this is
    * always where a trip's legs lead back to, whether they came from a fixed leg run or an
    * expanded [[PendingDecision]].
    */
  private def peekNextActivity(remaining: RemainingQueue): Option[Activity] =
    remaining.dequeue.collect { case (a: Activity, _) => a }

  private def modeLabel(mode: ConcreteMode): String = mode.toString.toLowerCase

  private def reportResolvedChoice(
    origin: Long,
    destination: Long,
    legs: List[AtomicLeg],
    requestedMode: String,
    source: String,
    strategyId: String,
    currentTick: Tick
  ): Unit =
    // Access/transfer/egress walks must not turn a transit choice into a walking choice.
    legs.find(_.mode != ConcreteMode.Walk).orElse(legs.headOption).foreach { mainLeg =>
      metricsReporter.reportModeChoiceDecision(origin, destination, requestedMode,
        modeLabel(mainLeg.mode), source, strategyId, currentTick)
    }

  /** Advance the plan by exactly one element, dispatching Activities/AtomicLegs/PendingDecisions
    * as appropriate. `pendingHint`, when present, carries the `strategyId`/`allowedModes` of the
    * [[PendingDecision]] whose resolution produced the leg now being started — used only when the
    * leg starting is the *first* one of a new contiguous run (see [[TripExecutionState.Traveling]]
    * for why this needs to be threaded through rather than re-derived).
    */
  def step(
    state: PersonState,
    currentTick: Tick,
    pendingHint: Option[(String, Set[ConcreteMode])] = None
  ): PlanStepResult =
    PlanCursor.advance(state.cursor) match {
      case ScheduleComplete(finalCursor) =>
        // Truncation may leave a terminal leg without a following Activity to flush it.
        val completed = state.tripExecution match {
          case t: TripExecutionState.Traveling => state.completeTrip(t.accumulatedDistance)
          case TripExecutionState.Idle => state
        }
        Finished(completed.copy(cursor = finalCursor))

      case Advanced(next) =>
        next.executed.last match {
          case activity: Activity => onArrivedAtActivity(state, next, activity, currentTick)
          case leg: AtomicLeg     => onLegAdvanced(state, next, leg, currentTick, pendingHint)
        }

      case pr: PendingResolutionRequired =>
        resolvePending(pr, state, currentTick)
    }

  private def onArrivedAtActivity(
    state: PersonState,
    next: PlanCursor,
    activity: Activity,
    currentTick: Tick
  ): PlanStepResult = {
    val baseState = state.tripExecution match {
      case t: TripExecutionState.Traveling => state.completeTrip(t.accumulatedDistance)
      case TripExecutionState.Idle         => state
    }
    val withCursor = baseState.copy(cursor = next)

    val activitySequence = next.executed.count(_.isInstanceOf[Activity]) - 1
    metricsReporter.reportActivityStart(
      activityType = activity.activityType,
      activitySequence = activitySequence,
      nodeId = activity.nodeId,
      endTime = activity.endTime.toString,
      currentTick = currentTick,
      eventId = activity.eventId
    )
    logDebug(s"$personId arrived at ${activity.activityType} (${activity.nodeId})")

    val departureTick = MinimumDwellLatenessPolicy.resolveDepartureTick(activity.endTime, currentTick)
    Awaiting(withCursor, departureTick)
  }

  private def onLegAdvanced(
    state: PersonState,
    next: PlanCursor,
    leg: AtomicLeg,
    currentTick: Tick,
    pendingHint: Option[(String, Set[ConcreteMode])]
  ): PlanStepResult = {
    val (tripId, replanStrategyId, replanAllowedModes, isFirstLegOfTrip) = state.tripExecution match {
      case t: TripExecutionState.Traveling => (t.tripId, t.replanStrategyId, t.replanAllowedModes, false)
      case TripExecutionState.Idle =>
        val (rid, rmodes) = pendingHint.getOrElse((DefaultReplanStrategyId, DefaultReplanAllowedModes))
        (nextTripId(state), rid, rmodes, true)
    }

    if (isFirstLegOfTrip) {
      val destActivityType = peekNextActivity(next.remaining).map(_.activityType).getOrElse("unknown")
      metricsReporter.recordTripStart(destActivityType, modeLabel(leg.mode))
    }
    metricsReporter.reportTripStarted(
      tripId,
      modeLabel(leg.mode),
      currentTick,
      originNode = state.currentPhysicalNodeId,
      destinationNode = peekNextActivity(next.remaining).map(_.nodeId),
      vehicleId = leg match {
        case pv: PrivateVehicleLeg => Some(pv.vehicle.id)
        case _ => None
      },
      legDestinationNode = leg match {
        case w: WalkLeg => Some(w.destinationNodeId)
        case t: TransitLeg => Some(t.alightingStop.nodeId)
        case _ => None
      },
      transitLine = leg match {
        case t: TransitLeg => Some(t.line)
        case _ => None
      }
    )

    val origin = physicalNodeIdBefore(state)
    val accumulatedDistance = state.tripExecution match {
      case t: TripExecutionState.Traveling => t.accumulatedDistance
      case _ => 0.0
    }

    leg match {
      case w: WalkLeg if w.spatial.nonEmpty =>
        val generation = Math.addExact(state.spatialWalkSequence, 1L)
        val begin = org.interscity.htc.model.spatial.walking.BeginSpatialWalk(generation,
          w.originNodeId, w.destinationNodeId, w.spatial.get)
        val traveling = TripExecutionState.Traveling(physicalNodeId = w.originNodeId, tripId = tripId,
          legStartTick = currentTick, replanStrategyId = replanStrategyId, replanAllowedModes = replanAllowedModes,
          accumulatedDistance = accumulatedDistance,
          spatialWalking = Some(org.interscity.htc.model.spatial.walking.SpatialPersonWalk(generation, begin)))
        reportFn(Map("person_id" -> personId, "origin" -> w.originNodeId, "destination" -> w.destinationNodeId,
          "link_id" -> w.spatial.get.linkId.toString, "tick" -> currentTick, "physical" -> true), "person_walking_start")
        LegStarted(state.copy(cursor = next, tripExecution = traveling, spatialWalkSequence = generation), None)
      case w: WalkLeg =>
        walkingHandler.initiateWalkingTrip(w, currentTick, logWarn) match {
          case Some(progress) =>
            val traveling = TripExecutionState.Traveling(
              physicalNodeId = w.originNodeId,
              tripId = tripId,
              legStartTick = currentTick,
              ptWait = None,
              replanStrategyId = replanStrategyId,
              replanAllowedModes = replanAllowedModes,
              accumulatedDistance = accumulatedDistance,
              walking = Some(progress)
            )
            LegStarted(state.copy(cursor = next, tripExecution = traveling), Some(progress.arrivalTick))
          case None =>
            abortCurrentRun(next, state, currentTick, s"no walking route ${w.originNodeId} -> ${w.destinationNodeId}")
        }

      case pv: PrivateVehicleLeg =>
        val destination = peekNextActivity(next.remaining).map(_.nodeId).getOrElse(origin)
        privateVehicleHandler.initiatePrivateVehicleTrip(origin, destination, pv, currentTick)
        val traveling = TripExecutionState.Traveling(
          physicalNodeId = origin,
          tripId = tripId,
          legStartTick = currentTick,
          ptWait = None,
          replanStrategyId = replanStrategyId,
          replanAllowedModes = replanAllowedModes,
          accumulatedDistance = accumulatedDistance
        )
        LegStarted(state.copy(cursor = next, tripExecution = traveling), None)

      case t: TransitLeg =>
        ptHandler.initiatePTTrip(t, currentTick)
        val timeoutTick = currentTick + state.ptWaitTimeoutTicks
        val traveling = TripExecutionState.Traveling(
          physicalNodeId = origin,
          tripId = tripId,
          legStartTick = currentTick,
          ptWait = Some(PTWaitState(currentTick, timeoutTick, t.alightingStop.nodeId, t.line)),
          replanStrategyId = replanStrategyId,
          replanAllowedModes = replanAllowedModes,
          accumulatedDistance = accumulatedDistance
        )
        LegStarted(state.copy(cursor = next, tripExecution = traveling), Some(timeoutTick))
    }
  }

  private def resolvePending(
    pr: PendingResolutionRequired,
    state: PersonState,
    currentTick: Tick,
    resolved: Option[Either[NoViableJourney, List[AtomicLeg]]] = None
  ): PlanStepResult = {
    val originNodeId = physicalNodeIdBefore(state)
    val destinationNodeId = peekNextActivity(pr.cursorWithoutHead.remaining).map(_.nodeId).getOrElse(originNodeId)
    val request = pr.pending.decision

    ModeDecisionEngineRegistry.get(request.strategyId) match {
      case None =>
        val reason = s"unknown strategyId ${request.strategyId}"
        logWarn(s"$personId: unknown mode-decision strategyId '${request.strategyId}' — should have failed scenario load validation")
        abortPendingDecision(pr, state, currentTick, reason)

      case Some(engine) =>
        val ctx = DecisionContext(
          weights = state.modeChoiceWeights,
          ownedVehicles = state.ownedVehicles,
          vehicleCurrentNode = state.vehicleCurrentNode,
          currentTick = currentTick,
          entityId = personId
        )
        if (deferDecisionsFn() && resolved.isEmpty)
          DecisionRequested(state, ModeDecisionQueryData(originNodeId, destinationNodeId, request, ctx),
            PersonDecisionKind.PendingPlan)
        else resolved.getOrElse(engine.decide(originNodeId, destinationNodeId, request, ctx)) match {
          case Right(legs) =>
            reportResolvedChoice(originNodeId, destinationNodeId, legs, "auto", "dynamic", request.strategyId, currentTick)
            val expanded = PlanCursor.expandPending(pr, legs)
            step(state.copy(cursor = expanded), currentTick, pendingHint = Some((request.strategyId, request.allowedModes)))
          case Left(NoViableJourney(reason)) =>
            logWarn(s"$personId: no viable journey for pending decision ($reason) — aborting this trip, resuming at the next activity")
            abortPendingDecision(pr, state, currentTick, reason)
        }
    }
  }

  /** A [[PendingDecision]] that could not be resolved at all (unknown strategyId, or
    * `NoViableJourney`) is treated the same as any other leg-initiation failure: no legs exist yet
    * for this trip, so there is nothing to drop but the pending decision itself —
    * `pr.cursorWithoutHead` already has it removed — and stepping resumes directly at whatever
    * comes next (normally the following `Activity`).
    */
  private def abortPendingDecision(pr: PendingResolutionRequired, state: PersonState, currentTick: Tick, reason: String): PlanStepResult = {
    reportFn(
      Map("event_type" -> "trip_aborted", "person_id" -> personId, "reason" -> reason, "tick" -> currentTick),
      "person_trip_aborted"
    )
    abortToNextActivity(state.copy(cursor = pr.cursorWithoutHead), currentTick)
  }

  /** Called when a person, self-woken while [[TripExecutionState.Traveling]] with a live
    * [[PTWaitState]], has reached that wait's `timeoutTick` without the vehicle ever loading them.
    * Re-consults the engine that produced the current trip's legs (or the documented default, see
    * `DefaultReplanStrategyId`) for a fresh route from the person's current physical position to
    * the next `Activity`, discarding only the remaining legs of the current run.
    */
  def replanAfterPTTimeout(
    state: PersonState,
    currentTick: Tick,
    resolved: Option[Either[NoViableJourney, List[AtomicLeg]]] = None
  ): PlanStepResult =
    state.tripExecution match {
      case t @ TripExecutionState.Traveling(physicalNodeId, _, _, Some(ptWait), replanStrategyId, replanAllowedModes, _, _, _) =>
        val waited = currentTick - ptWait.waitingSinceTick
        logWarn(s"$personId PT wait for line ${ptWait.line} timed out after $waited ticks — triggering replan")

        val (_, afterCurrentRun) = state.cursor.remaining.dropCurrentLegRun
        val destinationNodeId = peekNextActivity(afterCurrentRun).map(_.nodeId).getOrElse(physicalNodeId)
        val stateAtActivityBoundary = state.copy(cursor = state.cursor.copy(remaining = afterCurrentRun))

        ModeDecisionEngineRegistry.get(replanStrategyId) match {
          case None =>
            reportFn(
              Map(
                "event_type" -> "pt_timeout_replan_failed",
                "person_id" -> personId,
                "line" -> ptWait.line,
                "reason" -> s"unknown replan strategyId $replanStrategyId",
                "tick" -> currentTick
              ),
              "person_pt_replan_failed"
            )
            abortToNextActivity(stateAtActivityBoundary, currentTick)

          case Some(engine) =>
            val ctx = DecisionContext(
              weights = state.modeChoiceWeights,
              ownedVehicles = state.ownedVehicles,
              vehicleCurrentNode = state.vehicleCurrentNode,
              currentTick = currentTick,
              entityId = personId
            )
            val request = ModeDecisionRequest(allowedModes = replanAllowedModes, strategyId = replanStrategyId)
            if (deferDecisionsFn() && resolved.isEmpty)
              DecisionRequested(state, ModeDecisionQueryData(physicalNodeId, destinationNodeId, request, ctx),
                PersonDecisionKind.PTTimeoutReplan)
            else resolved.getOrElse(engine.decide(physicalNodeId, destinationNodeId, request, ctx)) match {
              case Right(legs) if ptWait.deniedAccessStationId.exists(station => legs.exists {
                  case leg: TransitLeg => leg.boardingStop.actorId == station
                  case _ => false
                }) =>
                val retry = Math.addExact(currentTick, state.disruptionPolicy.reconsiderAfterTicks)
                Awaiting(state.copy(tripExecution = t.copy(ptWait = Some(ptWait.copy(timeoutTick = retry)))), retry)
              case Right(legs) =>
                val previousMode = state.cursor.executed.lastOption.collect {
                  case leg: AtomicLeg => modeLabel(leg.mode)
                }.getOrElse("unknown")
                reportResolvedChoice(physicalNodeId, destinationNodeId, legs, previousMode,
                  "pt_timeout_replan", replanStrategyId, currentTick)
                reportFn(
                  Map(
                    "event_type" -> "pt_timeout_replanned",
                    "person_id" -> personId,
                    "line" -> ptWait.line,
                    "new_leg_count" -> legs.size,
                    "tick" -> currentTick
                  ),
                  "person_pt_replanned"
                )
                val replanned = PlanCursor.expandReplan(state.cursor, legs)
                step(state.copy(cursor = replanned), currentTick, pendingHint = Some((replanStrategyId, replanAllowedModes)))
              case Left(NoViableJourney(reason)) =>
                reportFn(
                  Map(
                    "event_type" -> "pt_timeout_replan_failed",
                    "person_id" -> personId,
                    "line" -> ptWait.line,
                    "reason" -> reason,
                    "tick" -> currentTick
                  ),
                  "person_pt_replan_failed"
                )
                abortToNextActivity(stateAtActivityBoundary, currentTick)
            }
        }

      case other =>
        logWarn(s"$personId replanAfterPTTimeout called without an active PT wait (tripExecution=$other) — resuming normal stepping")
        step(state, currentTick)
    }

  def completeRoutingDecision(
    state: PersonState,
    currentTick: Tick,
    kind: PersonDecisionKind,
    result: Either[NoViableJourney, List[AtomicLeg]]
  ): PlanStepResult = kind match {
    case PersonDecisionKind.PendingPlan =>
      PlanCursor.advance(state.cursor) match {
        case pr: PendingResolutionRequired => resolvePending(pr, state, currentTick, Some(result))
        case _ => step(state, currentTick)
      }
    case PersonDecisionKind.PTTimeoutReplan =>
      replanAfterPTTimeout(state, currentTick, Some(result))
  }

  /** Called when a person self-wakes while [[TripExecutionState.Traveling]] with no PT wait —
    * i.e. a walking leg has just arrived (private-vehicle legs never self-schedule; see
    * `onLegAdvanced`).
    */
  def completeSpatialWalk(state: PersonState, distance: Double, currentTick: Tick): PlanStepResult = {
    val traveling = state.tripExecution.asInstanceOf[TripExecutionState.Traveling]
    require(traveling.spatialWalking.nonEmpty && distance.isFinite && distance >= 0.0,
      "physical completion without an active measured walk")
    continueAfterWalkArrival(state.copy(tripExecution = traveling.copy(spatialWalking = None,
      walking = Some(model.mobility.entity.state.WalkingLegProgress(distance, currentTick)))), currentTick)
  }

  def failSpatialWalk(state: PersonState, currentTick: Tick, reason: String): PlanStepResult =
    abortCurrentRun(state.cursor, state, currentTick, s"physical walking rejected: $reason")

  def continueAfterWalkArrival(state: PersonState, currentTick: Tick): PlanStepResult =
    (state.cursor.executed.lastOption, state.tripExecution) match {
      case (Some(w: WalkLeg), t: TripExecutionState.Traveling) =>
        if (t.spatialWalking.nonEmpty) return LegStarted(state, t.spatialWalking.flatMap(_.retryAt))
        val progress = t.walking.getOrElse(throw new IllegalStateException("walking arrival without recorded route distance"))
        if (currentTick < progress.arrivalTick) LegStarted(state, Some(progress.arrivalTick))
        else {
          walkingHandler.reportWalkingCompleted(currentTick - t.legStartTick, currentTick, progress.distance)
          metricsReporter.reportTripAndLegMetrics("walk", t.tripId, t.legStartTick, currentTick,
            currentTick - t.legStartTick, Some(progress.distance), Some(0L), currentTick)
          step(state.copy(tripExecution = t.copy(physicalNodeId = w.destinationNodeId,
            accumulatedDistance = t.accumulatedDistance + progress.distance, walking = None)), currentTick)
        }
      case _ =>
        logWarn(s"$personId woke without an active walking leg — keeping its current plan position")
        LegStarted(state, None)
    }

  def resumeDisruptedJourney(state: PersonState, currentTick: Tick): PlanStepResult = {
    import org.interscity.htc.model.disruption.*
    if (state.disruptionRetryTick.exists(_ > currentTick))
      return Awaiting(state, state.disruptionRetryTick.get)
    (state.cursor.executed.lastOption, state.tripExecution) match {
      case (Some(pv: PrivateVehicleLeg), t: TripExecutionState.Traveling) =>
        val activeKnowledge = state.disruptionKnowledge.filter(o =>
          currentTick < o.clearanceTick.getOrElse(o.observedTick + state.disruptionPolicy.reconsiderAfterTicks))
        val avoided = activeKnowledge.filterNot(_.entryAllowed).map(_.linkId).toSet
        val (_, afterLegs) = state.cursor.remaining.dropCurrentLegRun
        val destination = peekNextActivity(afterLegs).map(_.nodeId).getOrElse(t.physicalNodeId)
        privateVehicleHandler.initiatePrivateVehicleTrip(t.physicalNodeId, destination, pv, currentTick,
          avoided, disruptionRecovery = true)
        reportFn(Map("person_id" -> personId, "origin_node" -> t.physicalNodeId,
          "destination_node" -> destination, "tick" -> currentTick), "person_disruption_journey_started")
        state.disruptionWait.foreach(wait => DisruptionOutcomes.reportWait(wait, currentTick, false, reportFn))
        LegStarted(state.copy(disruptionRetryTick = None, disruptionWait = None, disruptionKnowledge = activeKnowledge,
          tripExecution = t.copy(legStartTick = currentTick)), None)
      case _ => throw new IllegalStateException("disruption retry without a private-vehicle journey")
    }
  }

  private def handleDisruptedVehicleJourney(state: PersonState, pv: PrivateVehicleLeg,
    t: TripExecutionState.Traveling, data: TripCompletedData, currentTick: Tick): PlanStepResult = {
    import org.interscity.htc.model.disruption.*
    require(data.vehicleId == pv.vehicle.id, "disruption completion from another vehicle")
    require(data.distanceTraveled.isFinite && data.distanceTraveled >= 0, "invalid interrupted distance")
    val knowledge = data.disruptionObservations.foldLeft(state.disruptionKnowledge)((all, o) =>
      all.filterNot(_.linkId == o.linkId) :+ o)
    val (_, afterLegs) = state.cursor.remaining.dropCurrentLegRun
    val noRoute = data.completionReason == "disruption_no_route"
    val denied = data.completionReason == "disruption_entry_denied"
    val preferred = state.disruptionPolicy.response
    val response = if (noRoute || (denied && preferred == JourneyResponse.Continue)) JourneyResponse.Wait else preferred
    var updated = state.copy(
      tripExecution = t.copy(physicalNodeId = data.finalNode, accumulatedDistance = t.accumulatedDistance + data.distanceTraveled),
      disruptionKnowledge = knowledge,
      interruptedJourneys = state.interruptedJourneys :+ InterruptedJourney(data.vehicleId, data.finalNode,
        currentTick, data.distanceTraveled, data.completionReason),
      cursor = state.cursor.copy(remaining = afterLegs))
    updated = privateVehicleHandler.updateVehicleLocation(pv.mode, data.finalNode, updated)
    var shouldWait = response == JourneyResponse.Wait
    var changedDestination = false
    response match {
      case JourneyResponse.ReturnToOrigin =>
        val originActivity = state.cursor.executed.reverseIterator.collectFirst { case a: Activity => a }
        originActivity.foreach { a =>
          changedDestination = true
          val skipped = remainingActivities(afterLegs)
          updated = updated.copy(cursor = updated.cursor.copy(remaining = RemainingQueue(List(a.copy(endTime = AtTick(currentTick))))),
            skippedActivities = updated.skippedActivities ++ skipped)
        }
      case JourneyResponse.SkipActivity =>
        afterLegs.dequeue.foreach { case (head, rest) =>
          val nextActivity = dropUntilActivity(rest)
          head match {
            case a: Activity if nextActivity.dequeue.exists(_._1.isInstanceOf[Activity]) =>
              changedDestination = true
              updated = updated.copy(cursor = updated.cursor.copy(remaining = nextActivity),
                skippedActivities = updated.skippedActivities :+ a)
            case _ => shouldWait = true
          }
        }
      case _ => ()
    }
    val removed = updated.skippedActivities.drop(state.skippedActivities.size)
    removed.foreach { activity =>
      DisruptionOutcomes.removedActivities.labels(response.toString).inc()
      reportFn(Map("person_id" -> personId, "vehicle_id" -> data.vehicleId,
        "trip_id" -> t.tripId, "response" -> response.toString,
        "activity_type" -> activity.activityType, "node_id" -> activity.nodeId,
        "tick" -> currentTick, "disruption_metrics_version" -> 1), "disruption_activity_removed")
    }
    if (changedDestination) {
      val current = updated.tripExecution.asInstanceOf[TripExecutionState.Traveling]
      updated = updated.copy(totalDistanceTraveled = updated.totalDistanceTraveled + current.accumulatedDistance,
        tripExecution = current.copy(tripId = nextTripId(updated), accumulatedDistance = 0.0))
    }
    reportFn(Map("person_id" -> personId, "vehicle_id" -> data.vehicleId, "node_id" -> data.finalNode,
      "distance" -> data.distanceTraveled, "response" -> response.toString, "tick" -> currentTick), "person_journey_interrupted")
    if (shouldWait) {
      val reconsider = currentTick + state.disruptionPolicy.reconsiderAfterTicks
      Awaiting(updated.copy(disruptionRetryTick = Some(reconsider),
        disruptionWait = Some(DisruptionWait(personId, data.vehicleId, "recovery", currentTick))), reconsider)
    } else resumeDisruptedJourney(updated, currentTick)
  }

  private def dropUntilActivity(queue: RemainingQueue): RemainingQueue = queue.dequeue match {
    case Some((_: Activity, _)) => queue
    case Some((_, rest)) => dropUntilActivity(rest)
    case None => queue
  }

  private def remainingActivities(queue: RemainingQueue): List[Activity] = queue.dequeue match {
    case Some((a: Activity, rest)) => a :: remainingActivities(rest)
    case Some((_, rest)) => remainingActivities(rest)
    case None => Nil
  }

  /** Called on [[TripCompletedData]] from a private vehicle. */
  def handleVehicleTripCompleted(state: PersonState, data: TripCompletedData, currentTick: Tick): PlanStepResult =
    (state.cursor.executed.lastOption, state.tripExecution) match {
      case (Some(pv: PrivateVehicleLeg), t: TripExecutionState.Traveling)
          if data.completionReason == "disruption_boundary" || data.completionReason == "disruption_no_route" ||
            data.completionReason == "disruption_entry_denied" || data.completionReason == "disruption_entry_plan_change" =>
        handleDisruptedVehicleJourney(state, pv, t, data, currentTick)
      case (Some(pv: PrivateVehicleLeg), t: TripExecutionState.Traveling) =>
        // #timewarp-trace
        TimeWarpTrace.trace(
          personId,
          currentTick,
          "person_trip_completed_matched",
          s"vehicleId=${data.vehicleId} legStartTick=${t.legStartTick} tripId=${t.tripId} " +
            s"mode=${modeLabel(pv.mode)} -- no reply-identity check against the request this answers"
        )
        val mode = modeLabel(pv.mode)
        val activityType = peekNextActivity(state.cursor.remaining).map(_.activityType).getOrElse("unknown")

        metricsReporter.recordTripEnd(activityType, mode, data.completionReason)
        if (data.wasTeleported) GPSMetrics.teleportCount.labels(mode).inc()

        metricsReporter.reportTripAndLegMetrics(
          mode = mode,
          tripId = t.tripId,
          departureTime = t.legStartTick,
          arrivalTick = currentTick,
          travelTime = data.travelTime,
          distance = Some(data.distanceTraveled),
          waitTime = Some(0L),
          currentTick = currentTick
        )
        metricsReporter.reportTripCompleted(
          vehicleId = data.vehicleId,
          distanceTraveled = data.distanceTraveled,
          travelTime = data.travelTime,
          completionReason = data.completionReason,
          totalDistance = state.totalDistanceTraveled + t.accumulatedDistance + data.distanceTraveled,
          completedTrips = state.completedTrips + 1,
          currentTick = currentTick
        )

        val updatedTraveling = t.copy(
          physicalNodeId = data.finalNode,
          accumulatedDistance = t.accumulatedDistance + data.distanceTraveled
        )
        var updatedState = state.copy(tripExecution = updatedTraveling)
        updatedState = privateVehicleHandler.updateVehicleLocation(pv.mode, data.finalNode, updatedState)
        step(updatedState, currentTick)

      case (executed, tripExecution) =>
        // #timewarp-trace
        TimeWarpTrace.trace(
          personId,
          currentTick,
          "person_trip_completed_mismatch",
          s"vehicleId=${data.vehicleId} lastExecuted=${executed.map(_.getClass.getSimpleName).getOrElse("none")} " +
            s"tripExecution=${tripExecution.getClass.getSimpleName} -- candidate rollback-orphaned-reply case: " +
            s"a genuine reply to a request this Person itself sent, arriving after a rollback reverted the " +
            s"cursor/tripExecution state the guard above depends on"
        )
        logWarn(
          s"$personId received TripCompleted from ${data.vehicleId} while not on a matching private vehicle leg " +
            "— likely stale after a replan/timeout, ignoring"
        )
        step(state, currentTick)
    }

  /** Called on a bus/subway unload request. Always replies via [[PersonPTTripHandler]] — see that
    * method's doc for why this is consistency-critical from the vehicle's perspective.
    *
    * @return the updated state, and `PlanStepResult` to dispatch (`None` when the person is
    *         staying on board and Person's own spontaneous scheduling is unaffected).
    */
  def handlePTUnloadRequest(
    event: ActorInteractionEvent,
    nodeId: Long,
    mode: ConcreteMode,
    state: PersonState,
    currentTick: Tick
  ): Option[PlanStepResult] =
    state.tripExecution match {
      case t: TripExecutionState.Traveling if t.ptWait.isDefined =>
        val ptWait = t.ptWait.get
        // #timewarp-trace
        TimeWarpTrace.trace(
          personId,
          currentTick,
          "person_pt_unload_matched",
          s"eventTick=${event.tick} eventSeq=${event.seq} senderId=${event.actorRefId} " +
            s"alightingNodeId=${ptWait.alightingNodeId} requestedNodeId=$nodeId " +
            s"-- no reply-identity check against the request this answers"
        )
        val alightingAllowed = event.data match {
          case data: model.mobility.entity.event.data.subway.SubwayRequestUnloadPassengerData => data.alightingAllowed
          case _ => true
        }
        val targetNode = if (mode == ConcreteMode.Subway && ptWait.alightingDenied) nodeId else ptWait.alightingNodeId
        val isArrival = ptHandler.handlePTUnloadRequest(event, nodeId, mode, targetNode,
          ptWait.boardedVehicleId, ptWait.boardedVehicleClassType, alightingAllowed)
        if (!isArrival) {
          if (!alightingAllowed && targetNode == nodeId && ptWait.boardedVehicleId.contains(event.actorRefId) &&
              ptWait.boardedVehicleClassType.exists(c => org.interscity.htc.core.util.str.StringUtil.getModelClassName(c) ==
                org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType))) {
            reportFn(Map("person_id" -> personId, "node_id" -> nodeId, "tick" -> currentTick), "person_rail_alighting_denied")
            Some(LegStarted(state.copy(tripExecution = t.copy(ptWait = Some(ptWait.copy(alightingDenied = true)))), None))
          } else None
        } else {
          val travelTime = currentTick - t.legStartTick
          val vehicleDistance = event.data match {
            case d: model.mobility.entity.event.data.bus.BusRequestUnloadPassengerData => d.vehicleDistance
            case d: model.mobility.entity.event.data.subway.SubwayRequestUnloadPassengerData => d.vehicleDistance
            case _ => 0.0
          }
          val rideDistance = ptWait.boardingDistance.map { boarding =>
            require(vehicleDistance.isFinite && vehicleDistance >= boarding, "PT odometer moved backwards")
            vehicleDistance - boarding
          }
          metricsReporter.reportTripAndLegMetrics(
            mode = modeLabel(mode),
            tripId = t.tripId,
            departureTime = t.legStartTick,
            arrivalTick = currentTick,
            travelTime = travelTime,
            distance = rideDistance,
            waitTime = ptWait.boardingTick.map(_ - t.legStartTick),
            currentTick = currentTick
          )
          reportFn(
            Map(
              "event_type" -> "pt_trip_completed",
              "person_id" -> personId,
              "line" -> ptWait.line,
              "alighting_node" -> nodeId,
              "travel_time" -> travelTime,
              "distance_traveled" -> rideDistance.getOrElse(0.0),
              "tick" -> currentTick
            ),
            "person_pt_trip_completed"
          )
          val updated = state.copy(tripExecution = t.copy(physicalNodeId = nodeId, ptWait = None,
            accumulatedDistance = t.accumulatedDistance + rideDistance.getOrElse(0.0)))
          if (mode == ConcreteMode.Subway && ptWait.alightingDenied) {
            val recovery = updated.copy(tripExecution = t.copy(physicalNodeId = nodeId,
              accumulatedDistance = t.accumulatedDistance + rideDistance.getOrElse(0.0),
              ptWait = Some(ptWait.copy(alightingDenied = false, boardedVehicleId = None,
                boardedVehicleClassType = None, boardingDistance = None, boardingTick = None))))
            reportFn(Map("person_id" -> personId, "node_id" -> nodeId, "tick" -> currentTick), "person_rail_reconsideration")
            Some(replanAfterPTTimeout(recovery, currentTick))
          } else Some(step(updated, currentTick))
        }
      case tripExecution =>
        // #timewarp-trace
        TimeWarpTrace.trace(
          personId,
          currentTick,
          "person_pt_unload_mismatch",
          s"eventTick=${event.tick} eventSeq=${event.seq} senderId=${event.actorRefId} nodeId=$nodeId " +
            s"tripExecution=${tripExecution.getClass.getSimpleName} -- candidate rollback-orphaned-reply case: " +
            s"this is a consistency-critical reply (see this method's own doc) being silently dropped by a " +
            s"guard a rollback may have reverted since the request was sent"
        )
        ptHandler.handlePTUnloadRequest(event, nodeId, mode, nodeId, alightingAllowed = false)
        logWarn(s"$personId received PT unload request while not waiting on a PT leg; replied without alighting")
        None
    }

  /** Called on [[PTLineNotOperationalData]]: the currently boarded/awaited PT line was ejected by
    * the operator. The trip is aborted the same way a leg-initiation failure is (see
    * [[abortCurrentRun]]) — there is no salvageable position to replan from mid-line-cancellation.
    */
  def handlePTLineNotOperational(data: PTLineNotOperationalData, state: PersonState, currentTick: Tick): PlanStepResult =
    abortCurrentRun(state.cursor, state, currentTick, s"PT line ${data.line} not operational")

  /** Drops the remaining legs of the current contiguous run and resumes stepping — used both when
    * a leg fails to even start (route not found, in [[onLegAdvanced]]) and when an in-flight PT
    * leg is cancelled outright ([[handlePTLineNotOperational]]).
    */
  private def abortCurrentRun(cursor: PlanCursor, state: PersonState, currentTick: Tick, reason: String): PlanStepResult = {
    logWarn(s"$personId aborting current trip: $reason")
    reportFn(
      Map("event_type" -> "trip_aborted", "person_id" -> personId, "reason" -> reason, "tick" -> currentTick),
      "person_trip_aborted"
    )
    val (_, rest) = cursor.remaining.dropCurrentLegRun
    abortToNextActivity(state.copy(cursor = cursor.copy(remaining = rest)), currentTick)
  }

  private def abortToNextActivity(state: PersonState, currentTick: Tick): PlanStepResult = {
    val completedDistance = state.tripExecution match {
      case t: TripExecutionState.Traveling => t.accumulatedDistance
      case _ => 0.0
    }
    step(state.copy(totalDistanceTraveled = state.totalDistanceTraveled + completedDistance,
      tripExecution = TripExecutionState.Idle), currentTick)
  }

  /** Send schedule complete notification to all owned vehicles. */
  def notifyVehiclesScheduleComplete(state: PersonState): Unit =
    state.ownedVehicles.foreach {
      case (_, vehicleRef) =>
        sendMessageFn(
          vehicleRef.id,
          vehicleRef.classType,
          PersonScheduleCompleteData(personId = personId),
          "PersonScheduleComplete",
          LoadBalancedDistributed
        )
    }
}
