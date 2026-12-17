package org.interscity.htc

package model.mobility.actor

import org.interscity.htc.model.rail.entity.event.data.RailStationAccessDenied

import core.actor.SimulationBaseActor
import core.actor.manager.loadbalance.migration.MigrationSnapshot
import core.entity.event.{ ActorInteractionEvent, SpontaneousEvent }
import core.types.Tick
import core.entity.actor.properties.Properties
import model.mobility.entity.state.{ PendingPersonRoutingDecision, PersonState, TripExecutionState }
import model.mobility.entity.state.plan.{ Activity, AtTick, ConcreteMode, PlanCursor, RemainingQueue, WalkLeg }
import model.mobility.entity.event.data.person.{ PassengerBoardedVehicleData, PersonScheduleCompleteData, TripCompletedData }
import model.mobility.entity.event.data.routing.ModeDecisionReplyData
import model.mobility.entity.event.data.bus.{ BusRequestUnloadPassengerData, BusUnloadPassengerData, PTLineNotOperationalData }
import model.mobility.entity.event.data.subway.{ SubwayRequestUnloadPassengerData, SubwayUnloadPassengerData }
import org.htc.protobuf.core.entity.event.control.execution.DestructEvent
import model.mobility.support.person.{ PersonDecisionKind, PersonMetricsReporter, PersonPTTripHandler, PersonPlanManager, PersonPrivateVehicleTripHandler, PersonWalkingTripHandler, PlanStepResult }
import model.mobility.util.AccountedRoutingConfig

import org.interscity.htc.core.api.SimulatorSettingsRegistry
import org.interscity.htc.core.metrics.core.ActorMetrics
import core.actor.trace.ActorTrace
import org.interscity.htc.core.util.str.StringPool

/** Person actor - Agent-based person in the simulation.
  *
  * In the person-centric model, Person actors:
  *   - Persist throughout the simulation day
  *   - Walk a [[model.mobility.entity.state.plan.PlanCursor]] one
  *     [[model.mobility.entity.state.plan.PlanElement]] at a time
  *   - Resolve [[model.mobility.entity.state.plan.PendingDecision]]s via a
  *     `model.mobility.decision.ModeDecisionEngine` when the plan calls for a dynamic mode choice
  *   - Activate private vehicles (Car, Bicycle, Motorcycle) as needed
  *   - Receive trip completion notifications
  *
  * Lifecycle (see `docs/PERSON_AGENT.md` for the full model):
  *   1. Person starts dwelling at the first `Activity` in the plan
  *   2. On departure (per `LatenessPolicy`), the plan cursor advances into the next element
  *   3. A `PendingDecision` is resolved into concrete `AtomicLeg`s via the requested
  *      `ModeDecisionEngine`; an already-concrete `AtomicLeg` (a "fixed" leg) is started directly
  *   4. Each leg is delegated to its mode's handler (walk/PT/private vehicle)
  *   5. On leg completion the cursor advances again — repeat until the next `Activity` or the plan
  *      is exhausted
  *
  * @param properties
  *   Actor properties
  */
class Person(
  private val properties: Properties
) extends SimulationBaseActor[PersonState](
      properties = properties
    ) {

  private def spatialWalkReplyKey = "spatial-walk-admission"
  private def spatialWalkReplyKind = org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialWalkReply.toString
  private def spatialWalk: Option[org.interscity.htc.model.spatial.walking.SpatialPersonWalk] = state.tripExecution match {
    case t: TripExecutionState.Traveling => t.spatialWalking
    case _ => None
  }
  private def setSpatialWalk(value: org.interscity.htc.model.spatial.walking.SpatialPersonWalk): Unit =
    state.tripExecution match {
      case t: TripExecutionState.Traveling => state = state.copy(tripExecution = t.copy(spatialWalking = Some(value)))
      case _ => ()
    }
  private def requestSpatialWalk(): Unit = spatialWalk.foreach { walk =>
    if (!walk.started) {
      setSpatialWalk(walk.copy(retryAt = None))
      val domain = walk.begin.route.firstDomain
      requestInteraction(domain.id, s"mobility.actor.${domain.kind}", walk.begin,
        org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialWalkCommand.toString,
        spatialWalkReplyKey, spatialWalkReplyKind)
    }
  }
  private def fromSpatialDomain(event: ActorInteractionEvent, sectionIndex: Int = 0): Boolean = spatialWalk.exists(w =>
    w.begin.route.sections.lift(sectionIndex).exists(section => event.actorRefId == section.domain.id &&
      core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
        core.util.str.StringUtil.getModelClassName(s"mobility.actor.${section.domain.kind}")))

  protected def perceptionTopology(config: org.interscity.htc.model.spatial.walking.SpatialLinkConfig):
    org.interscity.htc.model.spatial.SpatialTopology =
    org.interscity.htc.model.spatial.walking.SpatialTopologyResources.get(core.change.ChangeRuntime(context.system).current, config)

  /** Shared by native people, civilians and police; samples only confirmed physical occupancy. */
  protected def spatialPerceptionOrigin(held: org.interscity.htc.model.spatial.walking.SpatialActivityHold):
    org.interscity.htc.model.spatial.geometry.Point2 = held.placement.footprint.pose.position
  protected final def resumeSpatialWake(): Unit = if (!beginSpatialObservation()) continueObservedWake()
  protected def automaticSpatialPerception: Boolean = true
  private def beginSpatialObservation(): Boolean = {
    if (!automaticSpatialPerception) return false
    import org.interscity.htc.model.spatial.*
    if (state.pendingSpatialObservation.nonEmpty) return true
    (state.spatialVision, state.spatialActivityHold) match {
      case (Some(config), Some(held)) if currentTick > 0 =>
        val id = Math.addExact(state.spatialObservationSequence, 1L)
        state = state.copy(spatialObservationSequence = id)
        SpatialPerception.prepare(id, currentTick, held.placement.entity, spatialPerceptionOrigin(held),
          config, perceptionTopology(config.topology)) match {
          case Left(status) =>
            recordSpatialObservation(SpatialObservation(id, currentTick - 1, status, held.placement.footprint.pose.position, Vector.empty))
            false
          case Right(pending) =>
            state = state.copy(pendingSpatialObservation = Some(pending))
            pending.domains.foreach { domain =>
              requestInteraction(domain.id, s"mobility.actor.${domain.kind}",
                SpatialDomainObservationRequest(id, pending.asOfTick, pending.observer, pending.origin,
                  config.rangeMeters, config.maxEntities, config.topology.topologySha256),
                SpatialPerception.RequestKind, SpatialPerception.key(id, domain), SpatialPerception.ReplyKind)
            }
            true
        }
      case _ => false
    }
  }
  private def recordSpatialObservation(observation: org.interscity.htc.model.spatial.SpatialObservation): Unit = {
    state = state.copy(lastSpatialObservation = Some(observation))
    report(Map("person_id" -> getEntityId, "tick" -> currentTick, "as_of_tick" -> observation.asOfTick,
      "status" -> observation.status.toString, "visible_count" -> observation.visible.size), "person_spatial_observation")
  }

  protected def spatialPerceptionReady: Boolean = state.spatialVision.isEmpty || state.lastSpatialObservation.exists(o =>
    o.asOfTick == currentTick - 1 && o.status == org.interscity.htc.model.spatial.SpatialObservationStatus.Complete)
  protected def spatialVisibleEntities: Option[Vector[org.interscity.htc.model.spatial.SpatialEntityRef]] =
    Option.when(state.spatialVision.nonEmpty && spatialPerceptionReady)(state.lastSpatialObservation.get.visible.map(_.entity))

  protected def extensionWakeSuspended: Boolean = false
  protected def beforeMobilityWake(): Option[Tick] = None
  protected def activityWakeTick(departureTick: Tick): Tick = departureTick
  protected def retainAfterPlanFinished(): Option[Tick] = None
  protected def retainPassiveAfterPlanFinished: Boolean = false

  private var currentPTVehicleRef: Option[(Long, String)] = None
  protected def scheduleCompleteReported: Boolean = state != null && state.scheduleCompleteReported
  protected def scheduleCompleteReported_=(value: Boolean): Unit = if (state != null) state.scheduleCompleteReported = value
  private def scheduleAlreadyTruncated: Boolean = state != null && state.scheduleAlreadyTruncated
  private def scheduleAlreadyTruncated_=(value: Boolean): Unit = if (state != null) state.scheduleAlreadyTruncated = value

  // ============================================================================
  // Support Classes (lazy initialization - created only when needed)
  // ============================================================================

  // Wrapper to adapt sendMessageTo signature from AnyRef to Any
  private def sendMessage(entityId: Long, shardId: String, data: Any, eventType: String, actorType: Any): Unit = {
    sendMessageTo(entityId, shardId, data.asInstanceOf[AnyRef], eventType, actorType.asInstanceOf[org.interscity.htc.core.enumeration.CreationTypeEnum])
  }

  private lazy val metricsReporter = new PersonMetricsReporter(
    personId = getEntityId,
    reportFn = (data, label) => {
      if (label == "person_trip_started" || label == "person_activity_start") reportMirrored(data, label)
      else report(data, label)
    },
    logInfo = logInfo
  )

  protected lazy val walkingHandler = new PersonWalkingTripHandler(
    personId = getEntityId,
    reportFn = reportMirrored,
    logDebug = logDebug,
    logError = logError
  )

  private lazy val ptHandler = new PersonPTTripHandler(
    personId = getEntityId,
    reportFn = report,
    sendMessageFn = sendMessage,
    logDebug = logDebug
  )

  private lazy val privateVehicleHandler = new PersonPrivateVehicleTripHandler(
    personId = getEntityId,
    sendMessageFn = sendMessage,
    logDebug = logDebug,
    registerAwaitedReplyFn = (key, kind) => registerAwaitedReply(key, kind)
  )

  private lazy val planManager = new PersonPlanManager(
    personId = getEntityId,
    walkingHandler = walkingHandler,
    ptHandler = ptHandler,
    privateVehicleHandler = privateVehicleHandler,
    metricsReporter = metricsReporter,
    reportFn = report,
    sendMessageFn = sendMessage,
    logDebug = logDebug,
    logWarn = logWarn,
    deferDecisionsFn = () => AccountedRoutingConfig.enabled
  )

  private def entryRoutingKey(workerId: Long): String = s"person-entry-routing:$workerId"
  private lazy val entryDecisionHandler = new model.mobility.support.person.PersonEntryDecisionHandler(
    stateFn = () => state, setStateFn = s => state = s, tickFn = () => currentTick,
    matchesTripFn = (vehicle, seq) => matchesAwaitedReply(privateVehicleHandler.vehicleTripAwaitKey(vehicle), "TripCompletedData", seq),
    workerFn = () => Option.when(AccountedRoutingConfig.enabled)(AccountedRoutingConfig.workerFor(getEntityId.toLong)),
    queryFn = (id, request) => requestInteraction(id, AccountedRoutingConfig.ActorClassType,
      org.interscity.htc.model.disruption.EntryRoutesQuery(request),
      model.mobility.entity.state.enumeration.EventTypeEnum.EntryRoutesQuery.toString,
      entryRoutingKey(id), "EntryRoutesQuery"),
    estimateFn = model.mobility.util.EntryRoutePlanner.estimate,
    replyFn = (id, shard, seq, decision) => sendMessageTo(entityId = id, shardId = shard,
      data = org.interscity.htc.model.disruption.VehicleEntryDecisionReply(seq, decision),
      eventType = model.mobility.entity.state.enumeration.EventTypeEnum.VehicleEntryDecisionReply.toString),
    reportFn = (data, label) => report(data, label))

  private def routingAwaitKey(workerId: Long): String = s"person-routing:$workerId"

  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean =
    event.data match {
      case reply: org.interscity.htc.model.spatial.SpatialDomainObservationReply =>
        !isAwaitingReply(org.interscity.htc.model.spatial.SpatialPerception.key(reply.observationId, reply.domain),
          org.interscity.htc.model.spatial.SpatialPerception.ReplyKind, reply.requestSeq)
      case d: org.interscity.htc.model.spatial.walking.SpatialWalkReply =>
        !isAwaitingReply(spatialWalkReplyKey, spatialWalkReplyKind, d.requestSeq)
      case d: org.interscity.htc.model.disruption.EntryRoutesReply =>
        !isAwaitingReply(entryRoutingKey(event.actorRefId), "EntryRoutesQuery", d.requestSeq)
      case d: ModeDecisionReplyData =>
        !isAwaitingReply(routingAwaitKey(event.actorRefId), "ModeDecisionQuery", d.requestSeq)
      case _ => super.isKnownSupersededReply(event)
    }

  /** Person should only re-register on the TM after migration if it was actually registered at
    * migration time. During private-vehicle trips, Person calls onFinishSpontaneous(None) and
    * yields TM ownership to the vehicle; a PT wait similarly has no self-scheduled wake worth
    * re-registering for after a migration (shard rebalancing is disabled anyway — see CLAUDE.md).
    * Walking legs keep Person on TM (scheduled to wake at arrival tick), same as dwelling at an
    * Activity, so those are allowed.
    */
  override protected def shouldRegisterOnTimeManagerAfterMigration(): Boolean =
    state != null && state.isSetScheduleOnTimeManager && state.pendingRoutingDecision.isEmpty &&
      state.pendingSpatialObservation.isEmpty && (
      state.tripExecution match {
        case TripExecutionState.Idle => true
        case _: TripExecutionState.Traveling =>
          state.cursor.executed.lastOption match {
            case Some(_: WalkLeg) => true
            case _                => false
          }
      }
    )

  /** Runs once, immediately after JSON deserialization (see `BaseActor.onFinishInitialize`):
    *
    *   1. Seeds `cursor` from `originalPlan` on a fresh scenario load — the native scenario JSON
    *      only ever carries `originalPlan`, never a `cursor` (there is nothing to resume yet), so
    *      `PersonState`'s default empty `cursor` needs this one-time seed. A migration-restored
    *      state (deserialized straight from a `MigrationSnapshot`, bypassing this hook) already
    *      carries its real in-progress `cursor` and is left untouched.
    *   2. Interns repeated str fields (activity types, node IDs, line names, stop IDs) so that
    *      all Person actors at city scale share canonical String instances instead of holding
    *      independent copies from JSON deserialization.
    */
  override protected def internStateStrings(s: PersonState): PersonState = {
    val seeded =
      if (s.cursor.executed.isEmpty && s.cursor.remaining.isEmpty && s.originalPlan.nonEmpty)
        s.copy(cursor = PlanCursor(executed = Nil, remaining = RemainingQueue(s.originalPlan)))
      else s
    seeded.withInternedStrings
  }

  /** Truncate plan elements whose Activity endTime exceeds the simulation duration.
    *
    * Called lazily on the first actSpontaneous (not onStart) so that SimulationManager has
    * already published htc.simulation.duration to SimulatorSettingsRegistry. Only ever rebuilds
    * the cursor from `originalPlan` — `originalPlan` itself is never mutated (kept for
    * provenance), and this only runs before the cursor has advanced at all.
    */
  private def applyScheduleTruncationIfNeeded(): Unit =
    if (!scheduleAlreadyTruncated) {
      scheduleAlreadyTruncated = true
      if (state != null) state = truncateIfEnabled(state)
    }

  private def truncateIfEnabled(s: PersonState): PersonState = {
    val truncate = SimulatorSettingsRegistry
      .get("htc.person.truncate-schedule-beyond-duration")
      .orElse(sys.env.get("HTC_PERSON_TRUNCATE_SCHEDULE"))
      .orElse(scala.util.Try(config.getString("htc.person.truncate-schedule-beyond-duration")).toOption)
      .exists(_.equalsIgnoreCase("true"))

    if (!truncate || s.originalPlan.isEmpty) return s

    SimulatorSettingsRegistry
      .get("htc.simulation.duration")
      .flatMap(v => scala.util.Try(v.toLong).toOption) match {
      case None =>
        logWarn(s"${getEntityId} htc.simulation.duration not set in registry — schedule truncation skipped")
        s
      case Some(duration) =>
        val cutIndex = s.originalPlan.indexWhere {
          case Activity(_, _, AtTick(t), _) => t > duration
          case _                         => false
        }
        if (cutIndex < 0) {
          s
        } else {
          val truncated = s.originalPlan.take(cutIndex)
          logDebug(
            s"${getEntityId} truncated plan to ${truncated.size}/${s.originalPlan.size} elements (duration=$duration)"
          )
          report(
            data = Map(
              "event_type" -> "schedule_truncated",
              "person_id" -> getEntityId,
              "remaining_count" -> truncated.size,
              "original_count" -> s.originalPlan.size,
              "simulation_duration" -> duration
            ),
            label = "person_schedule_truncated"
          )
          s.copy(cursor = PlanCursor(executed = Nil, remaining = RemainingQueue(truncated)))
        }
    }
  }

  override protected def onHorizonFinalization(horizon: Tick): Unit = {
    if (state != null) state.disruptionWait.foreach { wait =>
      org.interscity.htc.model.disruption.DisruptionOutcomes.reportWait(wait, horizon, true,
        (data, label) => report(data, label))
    }
  }

  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    applyScheduleTruncationIfNeeded()
    if (state == null) {
      logWarn(s"${getEntityId} actSpontaneous called with null state at tick=$currentTick — unscheduling")
      onFinishSpontaneous(None)
      return
    }

    if (spatialWalk.nonEmpty) {
      val walk = spatialWalk.get
      if (!walk.started && walk.retryAt.forall(_ <= currentTick)) requestSpatialWalk()
      onFinishSpontaneous(walk.retryAt.filter(_ > currentTick))
      return
    }

    if (beginSpatialObservation()) return
    continueObservedWake()
  }

  protected final def continueObservedWake(): Unit = {
    val extensionWake = beforeMobilityWake()
    if (extensionWakeSuspended || extensionWake.nonEmpty) {
      onFinishSpontaneous(if (extensionWakeSuspended) None else extensionWake)
      return
    }

    if (state.isScheduleComplete)
      ActorMetrics.spontaneousEventAfterCompletion.labels(getClass.getSimpleName, "spontaneous").inc()

    if (state.disruptionRetryTick.nonEmpty) {
      dispatch(planManager.resumeDisruptedJourney(state, currentTick))
      return
    }
    state.tripExecution match {
      case t: TripExecutionState.Traveling if t.ptWait.isDefined =>
        dispatch(planManager.replanAfterPTTimeout(state, currentTick))
      case _: TripExecutionState.Traveling =>
        dispatch(planManager.continueAfterWalkArrival(state, currentTick))
      case TripExecutionState.Idle =>
        dispatch(planManager.step(state, currentTick))
    }
  }

  /** `TripCompletedData` is guarded by `isAwaitingReply`/`registerAwaitedReply`
    * (docs/TIME_WARP_DESIGN.md's 2026-09-06 live-incident entry, extended to Person here -- see
    * `PersonPrivateVehicleTripHandler.vehicleTripAwaitKey`) so a rollback-orphaned reply to a
    * since-retracted `StartTrip` is dropped without touching state, instead of matching a stale
    * `state.tripExecution` shape by coincidence. The remaining branches
    * (`PassengerBoardedVehicleData`/PT unload requests) still only guard on `state.tripExecution`/
    * `currentPTVehicleRef`, both of which a rollback can revert independently of whether the reply
    * in hand is still the one that guard was set up for -- the `#timewarp-trace` calls below exist
    * to prove or disprove that remaining gap against a real repro run: for each branch, compare
    * `event.tick`/`event.seq` (identity of the send this reply answers) to `currentTick`/the
    * actor-local expected-reply markers.
    */
  override def actInteractWith(event: ActorInteractionEvent): Unit = {
    core.actor.trace.TimeWarpTrace.trace(
      getEntityId.toString,
      currentTick,
      "person_interact_enter",
      s"eventTick=${event.tick} eventSeq=${event.seq} eventType=${event.eventType} " +
        s"senderId=${event.actorRefId} tripExecution=${state.tripExecution.getClass.getSimpleName} " +
        s"currentPTVehicleRef=$currentPTVehicleRef"
    )
    event.data match {
      case reply: org.interscity.htc.model.spatial.SpatialDomainObservationReply =>
        import org.interscity.htc.model.spatial.*
        state.pendingSpatialObservation.filter(p => reply.observationId == p.id && reply.asOfTick == p.asOfTick &&
          p.domains.contains(reply.domain) && event.actorRefId == reply.domain.id &&
          core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
            core.util.str.StringUtil.getModelClassName(s"mobility.actor.${reply.domain.kind}") &&
          matchesAwaitedReply(SpatialPerception.key(p.id, reply.domain), SpatialPerception.ReplyKind, reply.requestSeq)).foreach { pending =>
          consumeAwaitedReply(SpatialPerception.key(pending.id, reply.domain))
          val bounded = if (pending.replies.map(_.placements.size).sum.toLong + reply.placements.size > pending.config.maxEntities)
            reply.copy(status = SpatialObservationStatus.BudgetExceeded, placements = Vector.empty) else reply
          val next = pending.copy(replies = pending.replies :+ bounded)
          state = state.copy(pendingSpatialObservation = Some(next))
          if (next.replies.size == next.domains.size) {
            recordSpatialObservation(SpatialPerception.finish(next, perceptionTopology(next.config.topology)))
            state = state.copy(pendingSpatialObservation = None)
            continueObservedWake()
          }
        }
      case reply: org.interscity.htc.model.spatial.walking.SpatialWalkReply =>
        if (fromSpatialDomain(event) && spatialWalk.exists(_.generation == reply.generation) &&
            matchesAwaitedReply(spatialWalkReplyKey, spatialWalkReplyKind, reply.requestSeq)) {
          consumeAwaitedReply(spatialWalkReplyKey)
          setSpatialWalk(org.interscity.htc.model.spatial.walking.SpatialPersonWalking.reply(spatialWalk.get, reply))
          import org.interscity.htc.model.spatial.walking.SpatialWalkStatus
          reply.status match {
            case SpatialWalkStatus.Started =>
              state = state.copy(spatialActivityHold = None)
              onFinishSpontaneous(None)
            case SpatialWalkStatus.Occupied => onFinishSpontaneous(reply.retryAt)
            case SpatialWalkStatus.Completed => dispatch(planManager.completeSpatialWalk(state, reply.distanceMeters, currentTick))
            case other => dispatch(planManager.failSpatialWalk(state, currentTick, other.toString))
          }
        }
      case update: org.interscity.htc.model.spatial.walking.SpatialWalkUpdate =>
        if (fromSpatialDomain(event, update.sectionIndex)) spatialWalk.flatMap(w =>
          org.interscity.htc.model.spatial.walking.SpatialPersonWalking.update(w, update)).foreach { next =>
          setSpatialWalk(next)
          if (update.completed) {
            if (next.begin.route.holdAtDestination)
              state = state.copy(spatialActivityHold = Some(org.interscity.htc.model.spatial.walking.SpatialActivityHold(
                next.begin.route.sections.last.domain, next.generation, update.placement)))
            dispatch(planManager.completeSpatialWalk(state, update.distanceMeters, currentTick))
          }
        }
      case d: org.interscity.htc.model.disruption.VehicleEntryDecisionRequest =>
        if (entryDecisionHandler.requested(event, d)) onFinishSpontaneous(None)
      case d: org.interscity.htc.model.disruption.EntryRoutesReply =>
        if (state.pendingEntryDecision.flatMap(_.workerId).contains(event.actorRefId) &&
          matchesAwaitedReply(entryRoutingKey(event.actorRefId), "EntryRoutesQuery", d.requestSeq)) {
          consumeAwaitedReply(entryRoutingKey(event.actorRefId))
          entryDecisionHandler.completed(d.options)
          onFinishSpontaneous(None)
        }
      case d: org.interscity.htc.model.disruption.VehicleDisruptionObserved =>
        val key = privateVehicleHandler.vehicleTripAwaitKey(d.vehicleId)
        if (d.vehicleId == event.actorRefId && matchesAwaitedReply(key, "TripCompletedData", d.tripRequestSeq)) {
          state = state.copy(disruptionKnowledge = state.disruptionKnowledge.filterNot(_.linkId == d.observation.linkId) :+ d.observation)
          report(Map("vehicle_id" -> d.vehicleId, "link_id" -> d.observation.linkId,
            "tick" -> currentTick, "intention" -> state.disruptionPolicy.response.toString), "person_disruption_observed")
        }
      case d: TripCompletedData =>
        // #timewarp-trace
        core.actor.trace.TimeWarpTrace.trace(
          getEntityId.toString,
          currentTick,
          "person_trip_completed",
          s"eventTick=${event.tick} eventSeq=${event.seq} vehicleId=${d.vehicleId} " +
            s"tripExecution=${state.tripExecution.getClass.getSimpleName}"
        )
        val correlateReply = requiresReplyCorrelation
        val awaitKey = privateVehicleHandler.vehicleTripAwaitKey(d.vehicleId)
        if (correlateReply && !isAwaitingReply(awaitKey, "TripCompletedData", d.requestSeq)) {
          // #timewarp-trace
          core.actor.trace.TimeWarpTrace.trace(
            getEntityId.toString,
            currentTick,
            "person_trip_completed_stale_reply",
            s"vehicleId=${d.vehicleId} requestSeq=${d.requestSeq} -- rollback-orphaned reply to a " +
              s"since-retracted StartTrip (or one this Person never sent); ignoring without touching state"
          )
          logWarn(
            s"$getEntityId: ignoring stale TripCompleted from ${d.vehicleId} (requestSeq=${d.requestSeq} " +
              "doesn't match the currently outstanding StartTrip) -- rollback-orphaned reply, see " +
              "docs/TIME_WARP_DESIGN.md §10"
          )
        } else {
          consumeAwaitedReply(awaitKey)
          dispatch(planManager.handleVehicleTripCompleted(state, d, currentTick))
        }

      case d: PassengerBoardedVehicleData =>
        // #timewarp-trace
        core.actor.trace.TimeWarpTrace.trace(
          getEntityId.toString,
          currentTick,
          "person_boarded_vehicle",
          s"eventTick=${event.tick} eventSeq=${event.seq} vehicleId=${d.vehicleId} " +
            s"priorCurrentPTVehicleRef=$currentPTVehicleRef overwriting=${currentPTVehicleRef.isDefined}"
        )
        currentPTVehicleRef = Some((d.vehicleId, d.vehicleClassType))
        require(d.vehicleDistance.isFinite && d.vehicleDistance >= 0.0, "invalid PT boarding odometer")
        state.tripExecution match {
          case t: TripExecutionState.Traveling if t.ptWait.nonEmpty =>
            state = state.copy(tripExecution = t.copy(ptWait = t.ptWait.map(_.copy(
              boardedVehicleId = Some(d.vehicleId), boardedVehicleClassType = Some(StringPool.intern(d.vehicleClassType)),
              boardingDistance = Some(d.vehicleDistance),
              boardingTick = Some(currentTick)))))
          case _ =>
        }
        state.pendingRoutingDecision match {
          case Some(pending) if pending.kind == PersonDecisionKind.PTTimeoutReplan.toString =>
            consumeAwaitedReply(routingAwaitKey(pending.workerId))
            state = state.copy(pendingRoutingDecision = None)
          case _ =>
        }

      case d: ModeDecisionReplyData =>
        state.pendingRoutingDecision match {
          case Some(pending) if pending.workerId == event.actorRefId &&
              matchesAwaitedReply(routingAwaitKey(pending.workerId), "ModeDecisionQuery", d.requestSeq) =>
            consumeAwaitedReply(routingAwaitKey(pending.workerId))
            val kind = PersonDecisionKind.valueOf(pending.kind)
            state = state.copy(pendingRoutingDecision = None)
            dispatch(planManager.completeRoutingDecision(state, currentTick, kind, d.result))
          case _ => logDebug(s"Ignoring superseded mode-decision reply from ${event.actorRefId}")
        }

      case d: BusRequestUnloadPassengerData =>
        // #timewarp-trace
        core.actor.trace.TimeWarpTrace.trace(
          getEntityId.toString,
          currentTick,
          "person_bus_unload_request",
          s"eventTick=${event.tick} eventSeq=${event.seq} nodeId=${d.nodeId} " +
            s"currentPTVehicleRef=$currentPTVehicleRef -- no reply-identity check before honoring this request"
        )
        planManager.handlePTUnloadRequest(event, d.nodeId, ConcreteMode.Bus, state, currentTick).foreach {
          result =>
            currentPTVehicleRef = None
            dispatch(result)
        }

      case denied: RailStationAccessDenied =>
        state.tripExecution match {
          case t: TripExecutionState.Traveling if t.ptWait.exists(w => w.boardedVehicleId.isEmpty && w.line == denied.line) &&
              state.cursor.executed.lastOption.exists {
                case leg: model.mobility.entity.state.plan.TransitLeg => leg.boardingStop.actorId == event.actorRefId
                case _ => false
              } && event.actorRefId == denied.stationId &&
              org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
                org.interscity.htc.core.util.str.StringUtil.getModelClassName("mobility.actor.SubwayStation") =>
            val retry = Math.addExact(currentTick, state.disruptionPolicy.reconsiderAfterTicks)
            state = state.copy(tripExecution = t.copy(ptWait = t.ptWait.map(_.copy(
              deniedAccessStationId = Some(denied.stationId), timeoutTick = retry))))
            report(Map("person_id" -> getEntityId, "station_id" -> denied.stationId, "tick" -> currentTick), "person_rail_access_denied")
            scheduleEvent(retry)
          case _ => ()
        }

      case d: SubwayRequestUnloadPassengerData =>
        // #timewarp-trace
        core.actor.trace.TimeWarpTrace.trace(
          getEntityId.toString,
          currentTick,
          "person_subway_unload_request",
          s"eventTick=${event.tick} eventSeq=${event.seq} nodeId=${d.nodeId} " +
            s"currentPTVehicleRef=$currentPTVehicleRef -- no reply-identity check before honoring this request"
        )
        planManager.handlePTUnloadRequest(event, d.nodeId, ConcreteMode.Subway, state, currentTick).foreach {
          result =>
            result match {
              case PlanStepResult.LegStarted(updated, None) if (updated.tripExecution match {
                case t: TripExecutionState.Traveling => t.ptWait.exists(_.boardedVehicleId.contains(event.actorRefId))
                case _ => false
              }) => ()
              case _ => currentPTVehicleRef = None
            }
            dispatch(result)
        }

      case d: PTLineNotOperationalData =>
        // #timewarp-trace
        core.actor.trace.TimeWarpTrace.trace(
          getEntityId.toString,
          currentTick,
          "person_pt_line_not_operational",
          s"eventTick=${event.tick} eventSeq=${event.seq} tripExecution=${state.tripExecution.getClass.getSimpleName}"
        )
        dispatch(planManager.handlePTLineNotOperational(d, state, currentTick))

      case _ =>
        logWarn(s"Person event not handled: ${event.eventType}")
    }
  }

  /** Applies one [[PlanStepResult]] to actor state and resolves the corresponding
    * spontaneous-event obligation. See [[PlanStepResult]]'s own doc for what each case means.
    */
  private def dispatch(result: PlanStepResult): Unit = result match {
    case PlanStepResult.Awaiting(newState, wakeTick) =>
      state = newState
      val next = activityWakeTick(wakeTick)
      onFinishSpontaneous(Option.unless(extensionWakeSuspended)(next))

    case PlanStepResult.LegStarted(newState, Some(nextTick)) =>
      state = newState
      onFinishSpontaneous(Some(nextTick))

    case PlanStepResult.LegStarted(newState, None) =>
      state = newState
      requestSpatialWalk()
      onFinishSpontaneous(None)

    case PlanStepResult.DecisionRequested(newState, query, kind) =>
      val workerId = AccountedRoutingConfig.workerFor(getEntityId.toLong)
      state = newState.copy(
        pendingRoutingDecision = Some(PendingPersonRoutingDecision(workerId, kind.toString))
      )
      requestInteraction(
        entityId = workerId,
        shardId = AccountedRoutingConfig.ActorClassType,
        data = query,
        eventType = model.mobility.entity.state.enumeration.EventTypeEnum.ModeDecisionQuery.toString,
        actorType = org.interscity.htc.core.enumeration.CreationTypeEnum.LoadBalancedDistributed,
        replyKey = routingAwaitKey(workerId),
        replyKind = "ModeDecisionQuery"
      )
      onFinishSpontaneous(None)

    case PlanStepResult.Finished(newState) =>
      state = newState
      val retain = retainAfterPlanFinished()
      if (retain.isEmpty) {
        logDebug(s"${getEntityId} completed daily schedule (${state.completedTrips} trips, ${state.totalDistanceTraveled}m)")
        if (!scheduleCompleteReported) {
          scheduleCompleteReported = true
          metricsReporter.reportScheduleComplete(
            totalTrips = state.completedTrips,
            totalDistance = state.totalDistanceTraveled,
            currentTick = currentTick
          )
        }
        planManager.notifyVehiclesScheduleComplete(state)
      }
      onFinishSpontaneous(retain, destruct = retain.isEmpty && !retainPassiveAfterPlanFinished)
  }

  /** Carries the boarding barrier's reply-linkage field (`currentPTVehicleRef`) across a shard
    * migration.
    *
    * `currentPTVehicleRef` is an actor-local `var`, not part of `PersonState`, so the default
    * `BaseActor.buildMigrationSnapshot` (which only serializes `state`) would silently drop it on
    * migration. `onDestruct` depends on it to answer the boarded Bus/Subway's unload barrier
    * (`expectedUnloadResponses`) on every path (commit `531ca55`) — losing it on migration reopens
    * that barrier deadlock. Follows the same override pattern `SimulationBaseActor` already uses
    * for `currentTick`/`lamportClock`/`relationships`.
    */
  override protected def buildMigrationSnapshot(): MigrationSnapshot = {
    val base = super.buildMigrationSnapshot()
    base.copy(
      currentPTVehicleRefId = currentPTVehicleRef.map(_._1).getOrElse(0L),
      currentPTVehicleRefClassType = currentPTVehicleRef.map(_._2).getOrElse("")
    )
  }

  /** Restores `currentPTVehicleRef` from a migration snapshot. See [[buildMigrationSnapshot]] for
    * why this must be carried explicitly.
    */
  override protected def applyMigrationSnapshot(snapshot: MigrationSnapshot): Unit = {
    super.applyMigrationSnapshot(snapshot)

    currentPTVehicleRef =
      if (snapshot.currentPTVehicleRefId != 0L)
        Some((snapshot.currentPTVehicleRefId, snapshot.currentPTVehicleRefClassType))
      else None
  }

  /** If Person dies while on board a PT vehicle (Bus or Subway), send isArrival=false so the
    * vehicle's unload counter completes and it is not stuck waiting forever.
    *
    * This covers the race between a DestructEvent and the vehicle's unload request arriving in
    * Person's mailbox — whichever order they appear, the vehicle always gets a response.
    */
  override def onDestruct(event: DestructEvent): Unit = {
    state.spatialActivityHold.foreach { held =>
      sendMessageTo(held.domain.id, s"mobility.actor.${held.domain.kind}",
        org.interscity.htc.model.spatial.walking.CancelSpatialWalk(held.generation),
        org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialWalkCommand.toString)
    }
    spatialWalk.foreach { walk =>
      walk.begin.route.sections.map(_.domain).distinct.foreach { domain =>
        sendMessageTo(domain.id, s"mobility.actor.${domain.kind}",
          org.interscity.htc.model.spatial.walking.CancelSpatialWalk(walk.generation),
          org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialWalkCommand.toString)
      }
    }
    currentPTVehicleRef.foreach { case (vehicleId, vehicleClassType) =>
      val responseData: AnyRef =
        if (vehicleClassType == "mobility.actor.Subway") SubwayUnloadPassengerData(isArrival = false)
        else BusUnloadPassengerData(isArrival = false)
      sendMessageTo(vehicleId, vehicleClassType, responseData, "UnloadPassengerResponse")
      logDebug(s"${getEntityId} sent isArrival=false to $vehicleId on destruct (still on board PT vehicle)")
    }
  }
}

/** Person companion object.
  */
object Person {
  def apply(properties: Properties): Person =
    new Person(properties)
}
