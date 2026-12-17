package org.interscity.htc

package model.mobility.actor

import org.interscity.htc.model.rail.entity.event.data.RailScheduleResult
import org.interscity.htc.model.rail.entity.event.data.SetRailDispatchSchedule
import org.interscity.htc.model.rail.entity.event.data.SetRailStationSchedule
import org.interscity.htc.model.rail.entity.event.enumeration.RailCommandStatus
import org.interscity.htc.model.rail.entity.event.enumeration.RailScheduleKind
import org.interscity.htc.model.rail.entity.state.model.RailServiceConditions
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey
import org.interscity.htc.model.rail.entity.state.model.RailServiceNotice
import org.interscity.htc.model.rail.support.RailManagedDispatchHandler
import org.interscity.htc.model.rail.support.RailScheduleValidation
import org.interscity.htc.model.rail.support.RailStationMaintenance

import org.interscity.htc.model.rail.entity.event.data.RailPublicationFailure
import org.interscity.htc.model.rail.entity.event.data.RailStationVisitRequest
import org.interscity.htc.model.rail.entity.event.data.RailStationVisitResponse
import org.interscity.htc.model.rail.entity.event.data.SetStationRestriction
import org.interscity.htc.model.rail.entity.state.model.RailStationNotice
import org.interscity.htc.model.rail.support.RailSharedData
import org.interscity.htc.model.rail.support.RailStationControlHandler

import core.actor.SimulationBaseActor
import org.interscity.htc.model.mobility.actor.Subway
import org.interscity.htc.model.mobility.entity.state.*
import org.interscity.htc.model.mobility.entity.state.{ SubwayState, SubwayStationState }

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.entity.actor.ShardActorId
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ ActorInteractionEvent, SpontaneousEvent }
import org.interscity.htc.core.entity.event.control.load.InitializeEvent
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.{ IdUtil, IdentifyUtil }
import org.interscity.htc.core.util.SimulationUtil
import org.interscity.htc.model.mobility.entity.event.data.subway.{ RegisterSubwayPassengerData, RegisterSubwayStationData, SubwayLoadPassengerData, SubwayRequestPassengerData }
import org.interscity.htc.model.mobility.entity.state.enumeration.{ EventTypeEnum, MovableStatusEnum, SubwayStationStateEnum }
import org.interscity.htc.model.mobility.entity.state.enumeration.SubwayStationStateEnum.{ Start, Working }
import org.interscity.htc.model.mobility.entity.state.model.{ RoutePathItem, SubwayInformation, SubwayLineInformation }
import org.interscity.htc.core.enumeration.CreationTypeEnum.LoadBalancedDistributed
import org.interscity.htc.core.enumeration.TimeManagerTypeEnum
import org.interscity.htc.core.metrics.model.hybrid.SubwayStationMetrics
import org.interscity.htc.model.mobility.support.subwaystation.{ PreparedSubway, SubwayPassengerManager, SubwayStationCreator }
import core.actor.trace.ActorTrace
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.rail.entity.event.enumeration.RailEventType
import org.interscity.htc.model.rail.support.RailStationRegistration
import scala.collection.mutable

class SubwayStation(
  private val properties: Properties
) extends SimulationBaseActor[SubwayStationState](
      properties = properties
    ) {

  protected lazy val simulationEnd: Tick = SimulationUtil.loadSimulationConfig().duration
  private var pendingSubwayAckCount: Int  = 0
  private var pendingSubwayNextTick: Option[Tick] = None
  private val dynamicInitPollIntervalTicks: Tick = 1L

  private case class PendingSubwaySpawn(creationTick: Tick, subway: SubwayInformation, stateJson: String)
  private val pendingSubwaySpawns: mutable.Map[Long, PendingSubwaySpawn] = mutable.Map.empty

  private def isTimeWarp: Boolean = getCurrentTimeManagerType == TimeManagerTypeEnum.TIME_WARP

  private lazy val subwayCreator = new SubwayStationCreator(
    getStateFn          = () => state,
    entityIdFn          = () => getEntityId,
    currentTickFn       = () => currentTick,
    reportFn            = (data, label) => reportMirrored(data, label),
    spawnDynamicActorFn = (ct, eid, sd) => {
      val managed = state.railBinding.nonEmpty && !usesAccountedRuntime
      if (managed) state = state.copy(railDispatch = state.railDispatch.copy(pendingBirths = state.railDispatch.pendingBirths + eid))
      try spawnDynamicActor(classType = ct, entityId = eid, stateData = sd)
      catch {
        case scala.util.control.NonFatal(error) =>
          if (managed) state = state.copy(railDispatch = state.railDispatch.copy(pendingBirths = state.railDispatch.pendingBirths - eid))
          throw error
      }
    },
    addDependencyFn     = (id, ref) => { dependencies(id) = ref },
    logWarnFn           = logWarn,
    logDebugFn          = logDebug,
    logErrorFn          = logError
  )

  private lazy val passengerManager = new SubwayPassengerManager(
    getStateFn    = () => state,
    entityIdFn    = () => getEntityId,
    currentTickFn = () => currentTick,
    reportFn      = (data, label) => reportMirrored(data, label),
    sendMessageFn = (entityId, shardId, data) => sendMessageTo(entityId, shardId, data)
  )

  override def onInitialize(event: InitializeEvent): Unit =
    super.onInitialize(event)

  override protected def internStateStrings(s: SubwayStationState): SubwayStationState = {
    require(!(s.garage && s.railBinding.nonEmpty && isTimeWarp), "managed rail dispatch currently requires conservative simulation time")
    s.copy(railBinding = s.railBinding.map(_.interned))
  }

  private lazy val managedDispatch = new RailManagedDispatchHandler(
    () => state.railDispatch, value => state = state.copy(railDispatch = value),
    () => state.railBinding.toList.flatMap(_.services.filter(_.dispatch).map(_.service)),
    key => {
      val base = state.lines(key.lineId)
      val service = state.railBinding.get.services.find(_.service == key).get
      val interval = service.intervalTicks.getOrElse(base.interval)
      val first = service.firstDepartureTick.orElse(base.firstDepartureTick).getOrElse(
        if (interval <= Long.MaxValue - state.startTick) state.startTick + interval else Long.MaxValue)
      (interval, first)
    },
    key => subwayCreator.hasManagedVehicle(key),
    (key, conditions, tick) => {
      val departed = subwayCreator.dispatchManaged(key, conditions, tick)
      departed
    },
    (key, conditions, revision, tick) => publishServiceNotice(key, conditions, revision, tick),
    (key, tick) => subwayCreator.managedAvailability(key, tick))

  protected def publishServiceNotice(key: RailServiceKey,
    conditions: RailServiceConditions, revision: Long, tick: Long): Unit = {
    report(Map("station_id" -> getEntityId, "line" -> key.lineId, "direction" -> key.direction,
      "headway_ticks" -> conditions.headwayTicks, "capacity_limit" -> conditions.capacity,
      "number_of_ports_limit" -> conditions.numberOfPorts,
      "next_departure_tick" -> state.railDispatch.observations.get(key.key).flatMap(_.nextDepartureTick),
      "tick" -> tick), "rail_service_changed")
    if (org.interscity.htc.core.shared.SharedState.enabled(context.system)) {
      require(!isTimeWarp, "shared rail service notices require conservative simulation time")
      RailSharedData.publish(org.interscity.htc.core.shared.SharedState(context.system).current,
        RailSharedData.serviceKey(getEntityId.toLong, key),
        RailServiceNotice(getEntityId.toLong, key, conditions, tick,
          state.railDispatch.observations.get(key.key).flatMap(_.nextDepartureTick)),
        getEntityId, revision, tick, failure => self ! failure)(using context.dispatcher)
    }
  }

  private def refreshStationMaintenance(): Unit = {
    val next = RailStationMaintenance.evaluate(state.railControl, state.railStationSchedule, currentTick)
    if (next != state.railControl) {
      state = state.copy(railControl = next)
      publishStationNotice()
      report(Map("station_id" -> getEntityId, "tick" -> currentTick, "closed" -> !next.accessAllowed), "rail_station_maintenance_changed")
    }
  }

  private def managedNext(dispatchNow: Boolean): Option[Tick] = {
    val departures = managedDispatch.evaluate(currentTick, simulationEnd, dispatchNow)
    val maintenance = RailStationMaintenance.nextBoundary(state.railStationSchedule, currentTick)
    (departures ++ maintenance).filter(_ < simulationEnd).minOption
  }

  private def refreshManagedWake(): Unit = {
    val desired = managedNext(dispatchNow = false)
    val next = (desired ++ nextSelfTick.filter(_ > currentTick)).minOption
    next.foreach(tick => scheduleEvent(tick))
  }

  override def requiresPostLoadRegistration: Boolean = true

  override def handlePostLoadRegistration(): Unit = {
    state.railBinding.foreach { binding =>
      RailStationRegistration.messages(getEntityId.toLong, binding).foreach {
        case (operatorId, registration) =>
          sendMessageTo(operatorId, "mobility.actor.RailServiceManager", registration,
            RailEventType.RegisterRailStation.toString,
            LoadBalancedDistributed)
      }
    }
    val nodeOpt = getDependencyOption(state.nodeId.toString).orElse(
      relationships.values.find(
        d => d.classType != null && d.classType.endsWith("Node")
      )
    )
    nodeOpt match {
      case Some(node) =>
        sendMessageTo(
          node.id,
          node.classType,
          RegisterSubwayStationData(
            lines = state.lines.keys.toList
          ),
          "RegisterSubwayStation",
          LoadBalancedDistributed
        )
        logDebug(s"SubwayStation ${getEntityId} registered with node ${node.id}")
      case None if state.nodeId != 0L =>
        logWarn(
          s"SubwayStation ${getEntityId}: relationships map empty (available keys: [${relationships.keys
              .mkString(", ")}]). " +
            s"Registering with node ${state.nodeId} via direct routing."
        )
        sendMessageTo(
          state.nodeId,
          "mobility.actor.Node",
          RegisterSubwayStationData(
            lines = state.lines.keys.toList
          ),
          "RegisterSubwayStation",
          LoadBalancedDistributed
        )
      case None =>
        logWarn(
          s"SubwayStation ${getEntityId}: could not find node dependency and nodeId is null. Registration skipped."
        )
    }
  }

  override protected def onDynamicActorInitialized(entityId: String, classType: String): Unit = {
    if (state.railBinding.nonEmpty) state = state.copy(railDispatch = state.railDispatch.copy(
      pendingBirths = state.railDispatch.pendingBirths - entityId.toLong))
    else {
      pendingSubwayAckCount -= 1
      if (pendingSubwayAckCount < 0) pendingSubwayAckCount = 0
    }
  }

  override def actSpontaneous(event: SpontaneousEvent): Unit =
    if (currentTick >= simulationEnd) {
      logDebug(
        s"SubwayStation ${getEntityId} reached simulation end tick=$simulationEnd, stopping scheduling"
      )
      onFinishSpontaneous(None)
    } else if (state.railBinding.nonEmpty) {
      refreshStationMaintenance()
      state.status = Working
      val next = managedNext(dispatchNow = state.railDispatch.pendingBirths.isEmpty)
      val poll = Option.when(state.railDispatch.pendingBirths.nonEmpty)(currentTick + dynamicInitPollIntervalTicks)
      onFinishSpontaneous((next ++ poll).minOption)
    } else if (pendingSubwayAckCount > 0) {
      onFinishSpontaneous(Some(currentTick + dynamicInitPollIntervalTicks))
    } else if (pendingSubwaySpawns.nonEmpty) {
      event.gvt.foreach(firePendingSubwaySpawns)
      onFinishSpontaneous(Some(currentTick + dynamicInitPollIntervalTicks))
    } else if (!usesAccountedRuntime && pendingSubwayNextTick.exists(currentTick < _)) {
      onFinishSpontaneous(pendingSubwayNextTick)
    } else
      state.status match
        case Start =>
          state.status = Working
          if (usesAccountedRuntime) subwayCreator.createSubwayFrom(state.lines)
          else if (isTimeWarp) stashPendingSubways(state.lines) else pendingSubwayAckCount = subwayCreator.createSubwayFrom(state.lines)
          scheduleNextTick()
        case Working =>
          if (usesAccountedRuntime) subwayCreator.createSubwayFrom(subwayCreator.filterLinesByNextTick())
          else if (isTimeWarp) stashPendingSubways(subwayCreator.filterLinesByNextTick())
          else pendingSubwayAckCount = subwayCreator.createSubwayFrom(subwayCreator.filterLinesByNextTick())
          scheduleNextTick()
        case _ =>
          logWarn(s"Event current status not handled ${state.status}")
          onFinishSpontaneous(None)

  protected def publishStationNotice(): Unit = {
    if (org.interscity.htc.core.shared.SharedState.enabled(context.system)) {
      require(getCurrentTimeManagerType != org.interscity.htc.core.enumeration.TimeManagerTypeEnum.TIME_WARP,
        "shared station notices currently require conservative simulation time")
      RailSharedData.publish(
        org.interscity.htc.core.shared.SharedState(context.system).current,
        RailSharedData.stationKey(getEntityId.toLong),
        RailStationNotice(getEntityId.toLong,
          state.railControl.accessAllowed, state.railControl.alightingAllowed, currentTick),
        getEntityId, state.railControl.revision, currentTick, failure => self ! failure)(using context.dispatcher)
    }
  }

  override protected def handleEvent: Receive = {
    case failure: RailPublicationFailure =>
      logError(s"Shared station publication failed for ${failure.key}: ${failure.reason}")
      report(Map("station_id" -> getEntityId, "key" -> failure.key, "reason" -> failure.reason), "rail_shared_publication_failed")
    case other => super.handleEvent(other)
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit =
    event.data match {
      case command: SetRailDispatchSchedule =>
        val owned = state.railBinding.toList.flatMap(_.services.filter(s => s.dispatch && s.operatorId == event.actorRefId).map(_.service))
        val authorized = org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
          org.interscity.htc.core.util.str.StringUtil.getModelClassName("mobility.actor.RailServiceManager") && owned.nonEmpty &&
          command.schedule.changes.forall(c => c.stationId == getEntityId.toLong && owned.contains(c.service)) &&
          command.schedule.holds.forall(h => owned.contains(h.service))
        val old = state.railDispatch.schedules.get(event.actorRefId.toString)
        val status = RailScheduleValidation.status(authorized,
          old.map(v => v.revision -> v), command.schedule.revision, command.schedule)
        if (status == RailCommandStatus.Applied) {
          state = state.copy(railDispatch = state.railDispatch.copy(schedules = state.railDispatch.schedules.updated(event.actorRefId.toString, command.schedule)))
          refreshManagedWake()
        }
        replyInteraction(event, RailScheduleResult(
          RailScheduleKind.Dispatch, command.schedule.revision, status), RailEventType.RailScheduleResult.toString)
      case command: SetRailStationSchedule =>
        val authorized = state.railBinding.exists(_.stationManagerId == event.actorRefId) &&
          org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
            org.interscity.htc.core.util.str.StringUtil.getModelClassName("mobility.actor.RailServiceManager") &&
          command.schedule.closures.forall(_.stationId == getEntityId.toLong)
        val old = state.railStationSchedule
        val status = RailScheduleValidation.status(authorized,
          Option.when(old.revision > 0)(old.revision -> old), command.schedule.revision, command.schedule)
        if (status == RailCommandStatus.Applied) {
          state = state.copy(railStationSchedule = command.schedule)
          refreshStationMaintenance()
          refreshManagedWake()
        }
        replyInteraction(event, RailScheduleResult(
          RailScheduleKind.Station, command.schedule.revision, status), RailEventType.RailScheduleResult.toString)
      case command: SetStationRestriction =>
        val authorized = state.railBinding.exists(_.stationManagerId == event.actorRefId) &&
          org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
            org.interscity.htc.core.util.str.StringUtil.getModelClassName("mobility.actor.RailServiceManager")
        val (control, result) = RailStationControlHandler.applyCommand(
          state.railControl, command, authorized, currentTick)
        if (control != state.railControl) {
          state = state.copy(railControl = control)
          publishStationNotice()
          report(Map("station_id" -> getEntityId, "tick" -> currentTick, "closed" -> !control.accessAllowed,
            "cause" -> command.cause.toString, "revision" -> control.revision), "rail_station_restriction_changed")
        }
        sendMessageTo(event.actorRefId, event.actorClassType, result, RailEventType.RailCommandResult.toString)
      case request: RailStationVisitRequest =>
        replyInteraction(event, RailStationVisitResponse(
          request.requestId, event.seq, state.railControl.alightingAllowed, getEntityId.toLong, state.railControl.revision),
          RailEventType.RailStationVisitResponse.toString)
      case d: RegisterSubwayPassengerData => passengerManager.handleRegisterPassenger(event, d.line)
      case d: SubwayRequestPassengerData  => passengerManager.handleSubwayRequestPassenger(event, d)
      case _                              => logWarn("Event not handled")
    }

  private def scheduleNextTick(): Unit = {
    val nextTickOpt = subwayCreator.computeNextTick(simulationEnd)
    pendingSubwayNextTick = nextTickOpt
    if (pendingSubwayAckCount > 0 || pendingSubwaySpawns.nonEmpty)
      onFinishSpontaneous(Some(currentTick + dynamicInitPollIntervalTicks))
    else
      onFinishSpontaneous(nextTickOpt, destruct = false)
  }

  /** Dequeues and prepares (state-safe, see `SubwayStationCreator.prepareSubwaysFrom`) at most
    * one subway per line in `lines`, stashing each in [[pendingSubwaySpawns]] instead of spawning
    * it immediately. Only used under Time Warp — see [[isTimeWarp]].
    */
  private def stashPendingSubways(lines: mutable.Map[String, SubwayLineInformation]): Unit =
    subwayCreator.prepareSubwaysFrom(lines).foreach {
      (p: PreparedSubway) =>
        pendingSubwaySpawns(p.subway.actorId) = PendingSubwaySpawn(currentTick, p.subway, p.stateJson)
    }

  /** Fires every stashed subway whose dequeue tick GVT has now passed — see
    * `docs/TIME_WARP_DESIGN.md`'s dynamic-actor-spawn entry for why this is the only point at
    * which the irrevocable `spawnDynamicActorFn` is safe to call. Any subway not yet cleared by
    * `gvt` stays stashed for a later poll.
    */
  private def firePendingSubwaySpawns(gvt: Tick): Unit = {
    val ready = pendingSubwaySpawns.collect { case (actorId, p) if p.creationTick <= gvt => actorId }.toList
    ready.foreach {
      actorId =>
        val p = pendingSubwaySpawns(actorId)
        subwayCreator.spawnPreparedSubway(p.subway, p.stateJson)
        dependencies(actorId.toString) = ShardActorId(entityId = actorId, classType = "mobility.actor.Subway")
        pendingSubwaySpawns.remove(actorId)
    }
    pendingSubwayAckCount += ready.size
  }

  /** GVT monotonicity (`docs/TIME_WARP_DESIGN.md` §3: GVT never decreases and no rollback can
    * ever reach a tick at or below it again) guarantees that once a rollback target is at or
    * before a stashed subway's dequeue tick, that dequeue never happened from the restored
    * state's perspective — nothing external was ever created for it, so the stash entry is simply
    * dropped rather than replayed.
    */
  override protected def onRollbackDiscardPending(targetTick: Tick): Unit =
    pendingSubwaySpawns.filterInPlace { case (_, p) => p.creationTick < targetTick }
}
