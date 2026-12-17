package org.interscity.htc
package model.mobility.actor

import core.actor.SimulationBaseActor
import core.types.Tick
import org.interscity.htc.model.mobility.entity.state.*

import core.entity.event.{ ActorInteractionEvent, SpontaneousEvent }
import org.interscity.htc.model.mobility.entity.state.NodeState
import org.interscity.htc.model.mobility.entity.state.enumeration.EventTypeEnum

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.control.load.InitializeEvent

import scala.collection.mutable
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.enumeration.CreationTypeEnum.LoadBalancedDistributed
import org.interscity.htc.model.mobility.entity.event.data.bus.RegisterBusStopData
import org.interscity.htc.model.mobility.entity.event.data.link.{ LinkCapacityFreedData, MicroBoundaryUpdateData, PermitReturnData, RegisterLinkCapacityData }
import org.interscity.htc.model.mobility.entity.event.data.signal.TrafficSignalChangeStatusData
import org.interscity.htc.model.mobility.entity.event.data.subway.RegisterSubwayStationData
import org.interscity.htc.model.mobility.entity.event.data.vehicle.{ CancelLinkAccessRequestData, RequestLinkAccessData }
import org.interscity.htc.model.mobility.entity.event.node.LinkAccessData
import org.interscity.htc.model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum.{ Green, Red }
import org.interscity.htc.model.mobility.support.node.NodeEventHandler
import org.interscity.htc.model.mobility.util.CityMapUtil
import org.interscity.htc.core.entity.actor.ShardActorId
import org.interscity.htc.core.util.str.StringPool

class Node(
  private val properties: Properties
) extends SimulationBaseActor[NodeState](
      properties = properties
    ) {

  protected def spatialTopology(config: org.interscity.htc.model.spatial.walking.SpatialLinkConfig):
    org.interscity.htc.model.spatial.SpatialTopology =
    org.interscity.htc.model.spatial.walking.SpatialTopologyResources.get(core.change.ChangeRuntime(context.system).current, config)

  private def scheduleNodeWake(tick: Tick): Unit =
    scheduleEvent((Some(tick).toList ++ nextSelfTick.filter(_ >= currentTick)).min)

  private def syncJunctionReservations(): Unit = state.spatial.filter(_.config.junction.nonEmpty).foreach { spatial =>
    val reservations = org.interscity.htc.model.spatial.walking.SpatialJunctionOccupancy.reservations(
      spatial.config, id => state.occupiedConnectors.getOrElse(id, 0))
    state = state.copy(spatial = Some(spatial.copy(vehicleOccupancy = reservations)))
  }

  private def canReserveJunction(connector: Long): Boolean =
    state.spatial.filter(_.config.junction.exists(_.connectorLinkId == connector)).forall { spatial =>
      org.interscity.htc.model.spatial.walking.SpatialJunctionOccupancy.canReserve(spatial,
        spatialTopology(spatial.config), connector, id => state.occupiedConnectors.getOrElse(id, 0), currentTick)
    }

  private lazy val spatialWalkingHandler = new org.interscity.htc.model.spatial.walking.SpatialLinkWalkingHandler(
    stateFn = () => state.spatial, setStateFn = value => state = state.copy(spatial = Some(value)),
    linkIdFn = () => getEntityId.toLong, endpointsFn = () => (getEntityId.toLong, getEntityId.toLong), tickFn = () => currentTick,
    topologyFn = config => spatialTopology(config),
    sendFn = (id, shard, data, kind) => sendMessageTo(id, shard, data, kind, LoadBalancedDistributed),
    scheduleFn = tick => scheduleNodeWake(tick), reportFn = (data, label) => report(data, label),
    domainFn = Some(() => org.interscity.htc.model.spatial.SpatialDomainRef(
      org.interscity.htc.model.spatial.SpatialDomainKind.Node, getEntityId.toLong)),
    domainShardFn = domain => s"mobility.actor.${domain.kind}",
    requestFn = Some((id, shard, data, kind, key, replyKind) => requestInteraction(id, shard, data, kind, key, replyKind)),
    consumeReplyFn = (key, kind, seq) => {
      val matched = matchesAwaitedReply(key, kind, seq)
      if (matched) consumeAwaitedReply(key)
      matched
    },
    passageRetryFn = begin => {
      val sections = begin.route.sections
      for {
        previous <- sections.lift(begin.sectionIndex - 1)
        next <- sections.lift(begin.sectionIndex + 1)
        retry <- nodeHandler.spatialPassageRetry(previous.domain.id, next.domain.id)
      } yield retry
    })

  override protected def validateRuntimeCapabilities(): Unit = if (state.spatial.nonEmpty) {
    require(core.util.SimulationClock.current.secondsPerTick == 1.0, "physical walking requires one-second scenario ticks")
    org.interscity.htc.model.spatial.walking.SpatialJunctionOccupancy.validate(state.spatial.get.config,
      spatialTopology(state.spatial.get.config), org.interscity.htc.model.spatial.SpatialDomainRef(
        org.interscity.htc.model.spatial.SpatialDomainKind.Node, getEntityId.toLong))
    syncJunctionReservations()
    spatialWalkingHandler.validate()
  }

  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case reply: org.interscity.htc.model.spatial.walking.SpatialTransferReply =>
      !isAwaitingReply(org.interscity.htc.model.spatial.walking.SpatialTransferProtocol.replyKey(reply.key, reply.phase),
        org.interscity.htc.model.spatial.walking.SpatialTransferProtocol.replyKind(reply.phase), reply.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }

  override protected def internStateStrings(s: NodeState): NodeState = {
    val internedConnections = mutable.Map.from(
      s.connections.map { case (k, v) => k -> v }
    )
    val internedApproachConnections = mutable.Map.from(
      s.approachConnections.map { case (k, v) => k -> v }
    )
    val internedSignals = mutable.Map.from(
      s.signals.map { case (k, v) => k -> v }
    )
    s.copy(
      spatial              = s.spatial.map(_.interned),
      links                = s.links,
      connections          = internedConnections,
      approachConnections  = internedApproachConnections,
      signals              = internedSignals
    )
  }

  private val pendingSignals
    : mutable.Map[Long, _root_.org.interscity.htc.model.mobility.entity.state.model.SignalState] =
    mutable.Map.empty

  private lazy val nodeHandler = new NodeEventHandler(
    getStateFn          = () => state,
    entityIdFn          = () => getEntityId,
    currentTickFn       = () => currentTick,
    pendingSignals      = pendingSignals,
    reportFn            = (data, label) => report(data, label),
    sendMessageFn       = (eid, shardId, data, eventType) =>
      sendMessageTo(eid, shardId, data, eventType, LoadBalancedDistributed),
    getLinkDependencyFn = linkId =>
      CityMapUtil.edgeLabelsById.get(linkId)
        .map(e => ShardActorId(entityId = e.id.toLong, classType = e.classType, shardBucket = e.resourceId)),
    logWarnFn           = logWarn,
    logDebugFn          = logDebug,
    spatialCanGrantFn   = connector => canReserveJunction(connector),
    spatialSyncFn       = () => syncJunctionReservations(),
    scheduleFn          = tick => scheduleNodeWake(tick)
  )

  override def onInitialize(event: InitializeEvent): Unit = {
    super.onInitialize(event)

    if (state != null) {
      if (pendingSignals.nonEmpty) {
        pendingSignals.foreach {
          case (phaseOrigin, signalState) =>
            state.signals.put(phaseOrigin, signalState)
        }
        pendingSignals.clear()
      }
    }
  }

  override protected def actSpontaneous(event: SpontaneousEvent): Unit = {
    nodeHandler.onDecisionTick()
    syncJunctionReservations()
    val nextSpatial = if (state.spatial.nonEmpty) spatialWalkingHandler.onTick() else None
    val nextDecision = Option.when(state.decisionScheduledFor > currentTick)(state.decisionScheduledFor)
    onFinishSpontaneous((nextSpatial ++ nextDecision).minOption)
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit =
    event.data match {
      case query: org.interscity.htc.model.spatial.SpatialDomainObservationRequest =>
        val domain = org.interscity.htc.model.spatial.SpatialDomainRef(
          org.interscity.htc.model.spatial.SpatialDomainKind.Node, getEntityId.toLong)
        replyInteraction(event, org.interscity.htc.model.spatial.SpatialPerception.domainReply(
          state.spatial, domain, query, event.seq, currentTick), org.interscity.htc.model.spatial.SpatialPerception.ReplyKind)
      case message: org.interscity.htc.model.spatial.walking.SpatialTransferMessage => spatialWalkingHandler.receiveTransfer(event, message)
      case command: org.interscity.htc.model.spatial.walking.SpatialWalkCommand => spatialWalkingHandler.receive(event, command)
      case d: RegisterBusStopData       => nodeHandler.handleRegisterBusStop(event, d)
      case d: RegisterSubwayStationData => nodeHandler.handleRegisterSubwayStation(event, d)
      case d: RequestLinkAccessData =>
        require(state.spatial.isEmpty || state.spatial.exists(_.config.junction.nonEmpty),
          "vehicles cannot enter an exclusive spatial pedestrian node")
        nodeHandler.handleRequestLinkAccess(event, d)
      case d: RegisterLinkCapacityData  => nodeHandler.handleRegisterLinkCapacity(d)
      case d: LinkCapacityFreedData     => nodeHandler.handleLinkCapacityFreed(d)
      case d: PermitReturnData          => nodeHandler.handlePermitReturn(event, d)
      case d: CancelLinkAccessRequestData => nodeHandler.handleCancelLinkAccessRequest(event, d)
      case d: MicroBoundaryUpdateData   => nodeHandler.handleBoundaryUpdate(event.actorRefId, d.snapshot)
      case d: TrafficSignalChangeStatusData =>
        if (state.spatial.nonEmpty) {
          val changes = org.interscity.htc.model.mobility.entity.event.data.signal.SignalAspectUpdate(d.phaseOrigin, d.signalState, d.nextTick) :: d.updates
          changes.foreach { change =>
            val old = state.signals.get(change.phaseOrigin)
            val missingAllowed = state.junction.bindingsOfOrigin(change.phaseOrigin).isEmpty
            def allowed(phase: org.interscity.htc.model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum): Boolean =
              phase == Green || phase == org.interscity.htc.model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum.Off
            spatialWalkingHandler.observeSignal(change.phaseOrigin, allowed(change.signalState.state), change.nextTick,
              old.map(s => allowed(s.state)).getOrElse(missingAllowed), old.map(_.nextTick).getOrElse(currentTick + 1))
          }
        }
        nodeHandler.handleReceiveSignalChangeStatus(event, d)
      case _ =>
        logWarn("Event not handled")
    }
}
