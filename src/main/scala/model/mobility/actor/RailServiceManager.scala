package org.interscity.htc.model.mobility.actor

import org.interscity.htc.model.rail.entity.event.data.RailScheduleResult
import org.interscity.htc.model.rail.entity.event.data.RegisterRailVehicleData
import org.interscity.htc.model.rail.support.RailOperationsHandler

import org.interscity.htc.model.rail.entity.event.data.RailCommandResult
import org.interscity.htc.model.rail.entity.event.enumeration.RailEventType
import org.interscity.htc.model.rail.support.RailProtestPolicyHandler
import org.interscity.htc.model.rail.support.RailSharedData

import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.SimulationUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.rail.entity.event.data.RegisterRailStationData
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.support.RailServiceManagerHandler

class RailServiceManager(properties: Properties) extends SimulationBaseActor[RailServiceManagerState](properties) {
  protected def simulationEndTick: Tick = SimulationUtil.loadSimulationConfig().duration

  private lazy val handler = new RailServiceManagerHandler(() => state, s => state = s,
    () => getEntityId, () => currentTick, (data, label) => report(data, label))

  private lazy val protestPolicy = new RailProtestPolicyHandler(
    () => state, s => state = s,
    linkId => RailSharedData.observation(
      org.interscity.htc.core.shared.SharedState(context.system).current, linkId, currentTick),
    (stationId, command) => sendMessageTo(stationId, "mobility.actor.SubwayStation", command,
      RailEventType.SetStationRestriction.toString),
    (data, label) => report(data, label))

  private lazy val operations = new RailOperationsHandler(
    () => state, s => state = s,
    (id, data, kind) => sendMessageTo(id, "mobility.actor.SubwayStation", data, kind.toString),
    (id, data, kind) => sendMessageTo(id, "mobility.actor.Subway", data, kind.toString))

  override protected def internStateStrings(s: RailServiceManagerState): RailServiceManagerState = {
    if (s.protestPolicies.nonEmpty) {
      require(getCurrentTimeManagerType != org.interscity.htc.core.enumeration.TimeManagerTypeEnum.TIME_WARP,
        "shared protest decisions currently require conservative simulation time")
      require(org.interscity.htc.core.shared.SharedState.enabled(context.system), "protest decisions require shared-state.enabled")
    }
    s.interned
  }

  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    val next = handler.evaluate(simulationEndTick)
    if (currentTick < simulationEndTick) operations.publishSchedules()
    if (currentTick < simulationEndTick && state.protestPolicies.nonEmpty) protestPolicy.evaluate(currentTick)
    onFinishSpontaneous(next)
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
    case data: RegisterRailStationData =>
      handler.register(event.actorRefId,
        StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName("mobility.actor.SubwayStation") &&
          event.actorType == CreationTypeEnum.LoadBalancedDistributed.toString, data)
      operations.publishSchedules()
    case registration: RegisterRailVehicleData =>
      val accepted = operations.registerVehicle(event.actorRefId, registration.service,
        StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName("mobility.actor.Subway") &&
          event.actorType == CreationTypeEnum.LoadBalancedDistributed.toString)
      report(Map("vehicle_id" -> event.actorRefId, "accepted" -> accepted, "tick" -> currentTick), "rail_vehicle_registration")
    case result: RailScheduleResult =>
      val station = StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName("mobility.actor.SubwayStation") &&
        state.registeredStations.contains(event.actorRefId.toString)
      val vehicle = StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName("mobility.actor.Subway") &&
        state.registeredVehicles.contains(event.actorRefId.toString)
      if ((station || vehicle) && result.revision == state.operationRevision)
        report(Map("target_id" -> event.actorRefId, "kind" -> result.kind.toString,
          "status" -> result.status.toString, "revision" -> result.revision), "rail_operation_schedule_result")
    case result: RailCommandResult =>
      if (StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName("mobility.actor.SubwayStation") &&
          state.protestDecisions.get(event.actorRefId.toString).exists(_.revision == result.revision))
        report(Map("station_id" -> event.actorRefId, "revision" -> result.revision,
          "status" -> result.status.toString, "closed" -> result.closed, "tick" -> result.appliedTick), "rail_station_command_result")
    case _ => logWarn(s"RailServiceManager $getEntityId received unsupported event ${event.eventType}")
  }
}
