package org.interscity.htc

package model.mobility.actor

import org.interscity.htc.model.rail.entity.event.data.RailPublicationFailure
import org.interscity.htc.model.rail.entity.event.data.SetLinkProtestCount
import org.interscity.htc.model.rail.entity.state.model.RailProtestObservation
import org.interscity.htc.model.rail.support.LinkProtestHandler
import org.interscity.htc.model.rail.support.RailSharedData

import core.actor.SimulationBaseActor
import core.actor.manager.loadbalance.migration.MigrationSnapshot
import core.types.Tick
import model.mobility.entity.event.node.LinkAccessData
import model.mobility.entity.event.data.link.PermitRevokeData
import core.entity.event.SpontaneousEvent

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.control.load.InitializeEvent
import org.interscity.htc.core.enumeration.CreationTypeEnum.LoadBalancedDistributed
import org.htc.protobuf.core.entity.event.control.execution.DestructEvent
import core.entity.event.EntityEnvelopeEvent
import core.util.{IdUtil, str}

import org.interscity.htc.model.mobility.entity.state.LinkState
import org.interscity.htc.model.mobility.entity.state.enumeration.SimulationModeEnum
import org.interscity.htc.model.mobility.entity.state.enumeration.EventTypeEnum
import org.interscity.htc.model.mobility.entity.state.model.{DynamicLinkCost, LinkRegister, VehicleInLane}
import org.interscity.htc.model.mobility.entity.event.data.*
import org.interscity.htc.model.mobility.entity.event.data.link.LinkInfoData
import org.interscity.htc.model.mobility.util.DynamicWeightCache
import org.interscity.htc.model.mobility.micro.strategy.{DefaultMicroSimulationStrategy, LaneChangeStrategy, MicroSimulationStrategy, NoLaneChangeStrategy}
import org.interscity.htc.core.enumeration.ReportTypeEnum
import org.interscity.htc.model.mobility.entity.event.data.VehicleLinkFlowData
import org.interscity.htc.core.metrics.model.hybrid.LinkMetrics
import org.interscity.htc.core.metrics.core.SchedulingMetrics
import org.interscity.htc.core.util.str.{StringPool, StringUtil}
import org.interscity.htc.model.mobility.entity.event.data.link.{LinkSignalStateData, MicroBoundaryUpdateData, RegisterLinkCapacityData, SubscribeMicroBoundaryData}
import org.interscity.htc.model.mobility.entity.event.data.routing.LinkCostChangedData
import org.interscity.htc.model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum
import org.interscity.htc.model.mobility.support.link.{LinkFollowingHandler, LinkMetricsReporter, LinkMicroSimulationHandler, LinkVehicleFlowHandler}

import scala.collection.mutable
import scala.util.Success

/** Hybrid link actor representing a road segment that can operate in MESO or MICRO simulation mode.
  *
  * <h2>Overview</h2> The Link actor manages vehicle flow through a road segment, supporting both:
  * <ul> <li><b>MESO mode</b>: Aggregate flow calculations using speed-density relationships</li>
  * <li><b>MICRO mode</b>: Individual vehicle dynamics with car-following and lane management</li>
  * </ul>
  *
  * <h2>Responsibilities</h2> <ul> <li>Vehicle entry/exit management</li> <li>Mode-specific traffic
  * simulation (delegated to strategies)</li> <li>Dynamic cost calculation for routing</li>
  * <li>Performance metrics and reporting</li> <li>Inter-actor communication (vehicles, nodes,
  * signals)</li> </ul>
  *
  * <h2>Micro Simulation</h2> In MICRO mode, the link: <ul> <li>Maintains per-lane vehicle
  * queues</li> <li>Executes sub-tick simulations (typically 10 sub-ticks per global tick)</li>
  * <li>Delegates car-following logic to [[MicroSimulationStrategy]]</li> <li>Delegates lane-change
  * logic to [[LaneChangeStrategy]]</li> <li>Publishes dynamic costs to Kafka for routing</li> </ul>
  *
  * <h2>Configuration</h2> Link behavior is configured via: <ul>
  * <li>`htc.routing.link-cost.publish-interval`: Cost publish frequency (ticks)</li>
  * <li>`htc.routing.link-cost.cache-ttl`: Cost cache TTL (ticks)</li> </ul>
  *
  * @param properties
  *   Actor properties including entity ID, shard configuration
  * @see
  *   LinkState for link state model
  * @see
  *   MicroSimulationStrategy for micro simulation algorithms
  * @see
  *   LaneChangeStrategy for lane change behavior
  */
class Link(
  private val properties: Properties
) extends SimulationBaseActor[LinkState](
      properties = properties
    ) {

  protected def spatialTopology(config: org.interscity.htc.model.spatial.walking.SpatialLinkConfig):
    org.interscity.htc.model.spatial.SpatialTopology =
    org.interscity.htc.model.spatial.walking.SpatialTopologyResources.get(core.change.ChangeRuntime(context.system).current, config)

  private lazy val spatialRoadHandler = new model.mobility.support.link.LinkSpatialRoadHandler(
    () => state, s => state = s, () => getEntityId.toLong, () => currentTick, spatialTopology)

  private lazy val spatialWalkingHandler = new org.interscity.htc.model.spatial.walking.SpatialLinkWalkingHandler(
    stateFn = () => state.spatial, setStateFn = value => state = state.copy(spatial = Some(value)),
    linkIdFn = () => getEntityId.toLong, endpointsFn = () => (state.from, state.to), tickFn = () => currentTick,
    topologyFn = config => spatialTopology(config),
    sendFn = (id, shard, data, kind) => sendMessageTo(id, shard, data, kind, LoadBalancedDistributed),
    scheduleFn = tick => scheduleLinkWake(tick), reportFn = (data, label) => report(data, label),
    domainShardFn = domain => s"mobility.actor.${domain.kind}",
    requestFn = Some((id, shard, data, kind, key, replyKind) => requestInteraction(id, shard, data, kind, key, replyKind)),
    consumeReplyFn = (key, kind, seq) => {
      val matched = matchesAwaitedReply(key, kind, seq)
      if (matched) consumeAwaitedReply(key)
      matched
    })

  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case reply: org.interscity.htc.model.spatial.walking.SpatialTransferReply =>
      !isAwaitingReply(org.interscity.htc.model.spatial.walking.SpatialTransferProtocol.replyKey(reply.key, reply.phase),
        org.interscity.htc.model.spatial.walking.SpatialTransferProtocol.replyKind(reply.phase), reply.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }

  override protected def validateRuntimeCapabilities(): Unit = {
    model.mobility.util.HybridRuntimeCapabilities.validateAccountedRouting(DynamicWeightCache.configuredStrategy,
      getCurrentTimeManagerType)
    val clock = core.util.SimulationClock.current
    require(state.spatial.isEmpty || clock.secondsPerTick == 1.0, "physical walking requires one-second scenario ticks")
    if (state.spatial.nonEmpty) {
      spatialRoadHandler.validate()
      spatialWalkingHandler.validate()
    }
    require(!state.downstreamLookahead || math.abs(state.microTimeStep - clock.secondsPerTick) < 1e-9,
      "downstream lookahead requires one physics step per scenario tick")
    if (clock.secondsPerTick != 1.0) {
      require(state.isMicroMode, "fractional clocks require every road Link to use MICRO")
      require(math.abs(state.microTimeStep * state.microTicksPerGlobalTick - clock.secondsPerTick) < 1e-9,
        "Link physics interval must equal the scenario tickDuration")
      require(DynamicWeightCache.configuredStrategy == "disabled",
        "fractional clocks require disabled dynamic routing until routing cost units are adapted")
    }
  }

  override protected def internStateStrings(s: LinkState): LinkState =
    s.copy(
      spatial = s.spatial.map(_.interned),
      disruptions = s.disruptions.map(d => d.copy(id = StringPool.intern(d.id))),
      disruptedTraversals = s.disruptedTraversals.map(t => t.copy(shardId = StringPool.intern(t.shardId))),
      following = s.following.copy(otherSubscribers = s.following.otherSubscribers.map(p =>
        p.copy(shardId = StringPool.intern(p.shardId)))),
      from = s.from,
      to   = s.to,
      pendingMicroEntries = s.pendingMicroEntries.map(p => p.copy(shardId=str.StringPool.intern(p.shardId))),
      mesoCapacityState = s.mesoCapacityState.copy(
        entries=s.mesoCapacityState.entries.map(p => p.copy(shardId=StringPool.intern(p.shardId))),
        exits=s.mesoCapacityState.exits.map(p => p.copy(shardId=StringPool.intern(p.shardId)))),
      pendingMesoExits = s.pendingMesoExits.map(p => p.copy(shardRefId = StringPool.intern(p.shardRefId))),
      accessAwaiting = s.accessAwaiting.map(p => p.copy(shardRefId = StringPool.intern(p.shardRefId))),
      microDelegations = s.microDelegations.map { case (id, p) => id -> p.internStrings },
      microAccessAwaiting = s.microAccessAwaiting.map { case (id, p) => id -> p.internStrings }
    )

  /** Tracks when each vehicle entered the link (for travel time calculation).
    * protected, not private: lets LinkMigrationSnapshotSpec drive this directly, same rationale as
    * the vehicle actors' link-wait fields.
    */
  protected val vehicleEntryTick: mutable.Map[Long, Tick] = mutable.Map.empty

  /** Accumulated waiting time per vehicle (seconds) */
  protected val vehicleWaitingSeconds: mutable.Map[Long, Double] = mutable.Map.empty

  /** `Link` had **no** `buildMigrationSnapshot`/`applyMigrationSnapshot` override at all before
    * this fix (`docs/TIME_WARP_DESIGN.md`'s checkpoint-completeness audit, 2026-08-07):
    * `vehicleEntryTick`/`vehicleWaitingSeconds` feed travel-time math sent to a departing vehicle
    * (`MicroLeaveLinkData`'s `avgSpeed`, `LinkVehicleFlowHandler`'s `travelTicks`) but are
    * actor-local `mutable.Map`s, invisible to a Time Warp rollback restore — a rollback that undoes
    * a vehicle's leave-event without also purging its now-stale map entry would compute a different
    * travel time for the same logical leave event on replay than the original live run did.
    * MICRO scheduling and exit-signal state are captured by the model snapshot hooks as well:
    * they control subsequent events and cannot be reconstructed from the vehicle maps alone.
    */
  private def captureLinkMigrationFields(base: MigrationSnapshot): MigrationSnapshot =
    base.copy(
      linkVehicleEntryTick = vehicleEntryTick.toMap,
      linkVehicleWaitingSeconds = vehicleWaitingSeconds.toMap
    )

  /** Restores what [[captureLinkMigrationFields]] captured. */
  private def restoreLinkMigrationFields(snapshot: MigrationSnapshot): Unit = {
    vehicleEntryTick.clear()
    vehicleEntryTick ++= snapshot.linkVehicleEntryTick
    vehicleWaitingSeconds.clear()
    vehicleWaitingSeconds ++= snapshot.linkVehicleWaitingSeconds
  }

  override protected def buildMigrationSnapshot(): MigrationSnapshot =
    captureLinkMigrationFields(super.buildMigrationSnapshot())

  override protected def applyMigrationSnapshot(snapshot: MigrationSnapshot): Unit = {
    super.applyMigrationSnapshot(snapshot)
    restoreLinkMigrationFields(snapshot)
  }

  /** Flag indicating if micro-tick simulation is scheduled */
  private var microTickScheduled: Boolean = false

  /** Current signal phase at the exit node of this link; None when uncontrolled. */
  private var signalAtExit: Option[TrafficSignalPhaseStateEnum] = None
  private var previousSignalAtExit: Option[TrafficSignalPhaseStateEnum] = None
  private var signalAtExitSinceTick: Tick = Long.MinValue

  protected def signalForMicroIntervalEndingAt(tick: Tick): Option[TrafficSignalPhaseStateEnum] =
    if (tick <= signalAtExitSinceTick) previousSignalAtExit else signalAtExit

  /** Grace-period counter for MICRO links: stays alive for MICRO_GRACE_TICKS extra ticks when empty
    * to avoid race conditions with late-arriving vehicles from previous batches.
    */
  private var emptyGraceTick: Int = 0
  private val MICRO_GRACE_TICKS: Int = 5

  override protected def captureModelSnapshot(): Map[String, String] =
    super.captureModelSnapshot() ++ Map(
      "hybrid.link.v1.microTickScheduled" -> microTickScheduled.toString,
      "hybrid.link.v1.signalAtExit" -> signalAtExit.fold("")(_.toString),
      "hybrid.link.v2.previousSignalAtExit" -> previousSignalAtExit.fold("")(_.toString),
      "hybrid.link.v2.signalAtExitSinceTick" -> signalAtExitSinceTick.toString,
      "hybrid.link.v1.emptyGraceTick" -> emptyGraceTick.toString
    )

  override protected def restoreModelSnapshot(metadata: Map[String, String]): Unit = {
    super.restoreModelSnapshot(metadata)
    microTickScheduled = metadata.get("hybrid.link.v1.microTickScheduled").exists(_.toBoolean)
    signalAtExit = metadata.get("hybrid.link.v1.signalAtExit").filter(_.nonEmpty).map(TrafficSignalPhaseStateEnum.valueOf)
    previousSignalAtExit = metadata.get("hybrid.link.v2.previousSignalAtExit").filter(_.nonEmpty).map(TrafficSignalPhaseStateEnum.valueOf)
    signalAtExitSinceTick = metadata.get("hybrid.link.v2.signalAtExitSinceTick").fold(Long.MinValue)(_.toLong)
    emptyGraceTick = metadata.get("hybrid.link.v1.emptyGraceTick").fold(0)(_.toInt)
  }

  /** Configuration: interval between dynamic cost publications (ticks) */
  private val costPublishInterval: Int =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getInt("htc.routing.link-cost.publish-interval")
    catch { case _: Exception => 10 }

  /** Configuration: TTL for cached dynamic costs (ticks) */
  private val cacheTtl: Int =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getInt("htc.routing.link-cost.cache-ttl")
    catch { case _: Exception => 60 }

  private lazy val metricsReporter = new LinkMetricsReporter(
    reportFn                   = (data, label) => report(data = data, label = label),
    entityIdFn                 = () => getEntityId,
    currentTickFn              = () => currentTick,
    cacheTtl                   = cacheTtl,
    costPublishInterval        = costPublishInterval,
    getLinkStateFn             = () => state,
    getVehicleEntryTickFn      = id => vehicleEntryTick.get(id),
    getVehicleWaitingSecondsFn = id => vehicleWaitingSeconds.getOrElse(id, 0.0),
    getRegisteredVehicleIdsFn  = () => state.registered.iterator.map(_.actorId).toIterable,
    logWarnFn                  = msg => logWarn(msg),
    publishCostFn              = (cost, ttl) => publishRoutingCost(cost, ttl),
    summaryWindowTicks         = core.api.SimulatorSettingsRegistry.effective.getLong("htc.report-manager.link-summary-window-ticks")
  )

  private def publishRoutingCost(cost: DynamicLinkCost, ttl: Int): scala.util.Try[Unit] =
    if (model.mobility.util.AccountedRoutingConfig.enabled) {
      model.mobility.util.AccountedRoutingConfig.workerIds.foreach { workerId =>
        sendMessageTo(
          entityId = workerId,
          shardId = model.mobility.util.AccountedRoutingConfig.ActorClassType,
          data = LinkCostChangedData(cost.linkId, cost.totalCost, currentTick),
          eventType = EventTypeEnum.LinkCostChanged.toString,
          actorType = LoadBalancedDistributed
        )
      }
      Success(())
    } else DynamicWeightCache.publishCost(cost, ttl)

  private def scheduleLinkWake(tick: Tick): Unit =
    scheduleEvent((Some(tick).toList ++ nextSelfTick.filter(_ >= currentTick)).min)

  private lazy val disruptionHandler = new model.mobility.support.link.LinkDisruptionHandler(
    stateFn = () => state, tickFn = () => currentTick, linkIdFn = () => getEntityId.toLong,
    sendFn = (id, shard, data, event) => sendMessageTo(entityId = id, shardId = shard, data = data,
      eventType = event, actorType = LoadBalancedDistributed),
    scheduleFn = tick => scheduleLinkWake(tick), reportFn = (data, label) => report(data, label))

  private lazy val followingHandler = new LinkFollowingHandler(
    stateFn = () => state,
    entityIdFn = () => getEntityId.toLong,
    currentTickFn = () => currentTick,
    sendFn = (id, shard, data, eventType) => sendMessageTo(
      entityId = id, shardId = shard, data = data, eventType = eventType, actorType = LoadBalancedDistributed)
  )

  private lazy val microSimHandler = new LinkMicroSimulationHandler(
    entityIdFn                    = () => getEntityId,
    currentTickFn                 = () => currentTick,
    sendMessageFn                 = (id, shard, d, et) => sendMessageTo(entityId = id, shardId = shard, data = d, eventType = et, actorType = LoadBalancedDistributed),
    getLinkStateFn                = () => state,
    setLinkStateFn                = s => state = s,
    getVehicleEntryTickFn         = id => vehicleEntryTick.get(id),
    removeVehicleEntryTickFn      = id => vehicleEntryTick.remove(id),
    getVehicleWaitingSecondsFn    = id => vehicleWaitingSeconds.getOrElse(id, 0.0),
    removeVehicleWaitingSecondsFn = id => vehicleWaitingSeconds.remove(id),
    vehicleWaitingSeconds         = vehicleWaitingSeconds,
    isMicroScheduledFn            = () => microTickScheduled,
    setMicroScheduledFn           = v => microTickScheduled = v,
    getSignalAtExitFn             = () => signalForMicroIntervalEndingAt(currentTick),
    metricsReporter               = metricsReporter,
    logDebugFn                    = msg => logDebug(msg),
    observeDisruptionsFn = tick => disruptionHandler.observeMicro(tick),
    spatialRestrictionsFn = tick => spatialRoadHandler.restrictions(tick),
    downstreamLeadersFn           = tick => followingHandler.leaders(tick),
    downstreamLaneLeaderFn        = tick => (road, lane, self) => followingHandler.laneLeader(tick, road, lane, self),
    reportFn = (data,label) => report(data,label),
    deliverExitFn = Some((id, shard, data) => microSchedulingHandler.exit(id, shard, data))
  )

  private lazy val microSchedulingHandler = new model.mobility.support.link.LinkMicroSchedulingHandler(
    stateFn = () => state,
    enabledFn = () => model.mobility.util.VehicleSimulationConfig.microDelegatedScheduling && supportsDelegatedScheduling,
    sendFn = (id, shard, data, event) => sendMessageTo(entityId = id, shardId = shard, data = data,
      eventType = event, actorType = LoadBalancedDistributed),
    leaveFn = id => leaveForVehicle(id)
  )

  private lazy val vehicleFlowHandler = new LinkVehicleFlowHandler(
    entityIdFn                  = () => getEntityId,
    currentTickFn               = () => currentTick,
    sendMessageFn               = (id, shard, d, et) => sendMessageTo(entityId = id, shardId = shard, data = d, eventType = et, actorType = LoadBalancedDistributed),
    scheduleEventFn             = tick => scheduleLinkWake(
      (Some(tick) ++ model.disruption.RoadDisruption.nextBoundary(state.disruptions, currentTick)).min),
    scheduleDelegatedFn         = (wake, tick) => scheduleDelegated(wake, tick),
    leaveVehicleFn              = id => leaveForVehicle(id),
    getLinkStateFn              = () => state,
    setLinkStateFn              = s => state = s,
    putVehicleEntryTickFn       = (id, t) => vehicleEntryTick.put(id, t),
    getVehicleEntryTickFn       = id => vehicleEntryTick.get(id),
    removeVehicleEntryTickFn    = id => vehicleEntryTick.remove(id),
    getOrUpdateVehicleWaitingFn = id => vehicleWaitingSeconds.getOrElseUpdate(id, 0.0),
    removeVehicleWaitingFn      = id => vehicleWaitingSeconds.remove(id),
    getVehicleWaitingSecondsFn  = id => vehicleWaitingSeconds.getOrElse(id, 0.0),
    isMicroScheduledFn          = () => microTickScheduled,
    setMicroScheduledFn         = v => microTickScheduled = v,
    metricsReporter             = metricsReporter,
    findVehicleLaneFn           = id => microSimHandler.findVehicleLane(id),
    findLeastOccupiedLaneFn     = () => microSimHandler.findLeastOccupiedLane(),
    logDebugFn                  = msg => logDebug(msg),
    reportFn                    = (data,label) => report(data,label),
    spatialEntryAllowedFn = (data, lane) => spatialRoadHandler.entryAllowed(data, lane),
    pendingAdmissionFn = (id,shard,seq,data) => disruptionHandler.beforeEntry(
      ActorInteractionEvent(tick=currentTick,lamportTick=currentTick,actorRefId=id,shardRefId=shard,
        actorPathRef="",actorClassType=shard,data=data,resourceId="",seq=seq),data),
    onMicroAdmittedFn            = (id, data, seq) => microSchedulingHandler.admit(id, data, seq),
    bicycleSpeedFn = () => model.mobility.util.MesoTrafficConfig.bicycleSpeedMps(context.system)
  )

  private lazy val mesoCapacityHandler = new model.mobility.support.link.LinkMesoCapacityHandler(
    stateFn=() => state,setStateFn=s => state=s,tickFn=() => currentTick,linkIdFn=() => getEntityId.toLong,
    sendFn=(id,shard,data,eventType) => sendMessageTo(entityId=id,shardId=shard,data=data,
      eventType=eventType,actorType=LoadBalancedDistributed),
    scheduleFn=tick => scheduleLinkWake(tick),reportFn=(data,label) => report(data,label),
    spatialEntryAllowedFn=data => spatialRoadHandler.entryAllowed(data, 0),
    enteredFn=id => {
      vehicleEntryTick.put(id,currentTick)
      vehicleWaitingSeconds.getOrElseUpdate(id,0.0)
      metricsReporter.onVehicleLoaded(isMicro=false)
    },
    leftFn=id => {
      val entered=vehicleEntryTick.remove(id)
      vehicleWaitingSeconds.remove(id)
      metricsReporter.onVehicleArrived(isMicro=false,travelTime=entered.map(t => (currentTick-t).toDouble).getOrElse(0.0))
    }
  )

  protected def publishProtestCount(): Unit = state.protest.foreach { observation =>
    require(getCurrentTimeManagerType != org.interscity.htc.core.enumeration.TimeManagerTypeEnum.TIME_WARP,
      "shared protest publication currently requires conservative simulation time")
    require(org.interscity.htc.core.shared.SharedState.enabled(context.system), "link protest counts require shared-state.enabled")
    RailSharedData.publish(
      org.interscity.htc.core.shared.SharedState(context.system).current,
      RailSharedData.protestKey(getEntityId.toLong),
      RailProtestObservation(observation.count, currentTick),
      getEntityId, Math.addExact(observation.revision, 1L), currentTick,
      failure => self ! failure)(using context.dispatcher)
  }

  override protected def handleEvent: Receive = {
    case failure: RailPublicationFailure =>
      logError(s"Shared protest publication failed for ${failure.key}: ${failure.reason}")
      report(Map("link_id" -> getEntityId, "key" -> failure.key, "reason" -> failure.reason), "rail_shared_publication_failed")
    case other => super.handleEvent(other)
  }

  override def onInitialize(event: InitializeEvent): Unit = {
    super.onInitialize(event)
    publishProtestCount()
    disruptionHandler.validate()
    if (state.isMicroMode) microSimHandler.initializeMicroMode()
    if (!model.mobility.util.AccountedRoutingConfig.enabled) metricsReporter.publishDynamicCost()
    logDebug(s"Link initialized: mode=${state.simulationMode}, lanes=${state.lanes}, length=${state.length}m")
  }

  override def requiresPostLoadRegistration: Boolean = true

  /** Seeds the entry Node's availableCapacity counter for this link, before any vehicle ever
    * requests access to it. See docs/CONGESTION_PROPAGATION_DESIGN.md. Deferred to the post-load
    * registration phase (rather than sent from onInitialize) because EAGER sources of different
    * classTypes load concurrently (LoadDataManager.handleLoadNext groups sources by classType and
    * advances every queue each round) — a Link can otherwise initialize and message its Node
    * before that Node exists yet. Post-load registration only fires once every EAGER source has
    * finished loading, so the target Node is guaranteed to be initialized here.
    */
  override def handlePostLoadRegistration(): Unit = {
    disruptionHandler.registerNextBoundary()
    val dependencyOpt =
      getDependencyOption(IdUtil.format(state.from)).orElse(
        relationships
          .get(IdUtil.format(state.from))
          .orElse(
            relationships.values.find(_.classType == "mobility.actor.Node")
          )
      )
    val nodeId = dependencyOpt.map(_.id).getOrElse(state.from)
    sendMessageTo(
      entityId  = nodeId,
      shardId   = "mobility.actor.Node",
      data      = RegisterLinkCapacityData(linkId = getEntityId.toLong, capacity = state.capacity.toInt,
        simulationMode = Some(state.simulationMode), capacityManagedByLink = state.mesoCapacity.nonEmpty,
        atomicTransfer = state.junctionGeometry.exists(_.atomicTransfer),
        junctionPath = state.junctionGeometry.toVector.flatMap(_.shape).map(p =>
          org.interscity.htc.model.spatial.geometry.Point2(p.x, p.y))),
      eventType = EventTypeEnum.RegisterLinkCapacity.toString,
      actorType = LoadBalancedDistributed
    )
    if (model.mobility.util.AccountedRoutingConfig.enabled) metricsReporter.publishDynamicCost()
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit =
    event.data match {
      case query: org.interscity.htc.model.spatial.SpatialDomainObservationRequest =>
        val domain = org.interscity.htc.model.spatial.SpatialDomainRef(
          org.interscity.htc.model.spatial.SpatialDomainKind.Link, getEntityId.toLong)
        replyInteraction(event, org.interscity.htc.model.spatial.SpatialPerception.domainReply(
          state.spatial, domain, query, event.seq, currentTick), org.interscity.htc.model.spatial.SpatialPerception.ReplyKind)
      case message: org.interscity.htc.model.spatial.walking.SpatialTransferMessage => spatialWalkingHandler.receiveTransfer(event, message)
      case command: org.interscity.htc.model.spatial.walking.SpatialWalkCommand => spatialWalkingHandler.receive(event, command)
      case data: SetLinkProtestCount =>
        val updated = LinkProtestHandler.update(state.protest, event.actorRefId,
          org.interscity.htc.core.util.str.StringUtil.getModelClassName(event.actorClassType) ==
            org.interscity.htc.core.util.str.StringUtil.getModelClassName(org.interscity.htc.model.civil.CivilActorClasses.Environment),
          data, currentTick)
        if (updated != state.protest) {
          state = state.copy(protest = updated)
          publishProtestCount()
          report(Map("link_id" -> getEntityId, "tick" -> currentTick, "protest_count" -> data.count), "link_protest_count")
        }
      case update: org.interscity.htc.model.disruption.OwnedDisruptionUpdate =>
        val ack = disruptionHandler.updateOwned(event, update)
        replyInteraction(event, ack, org.interscity.htc.model.disruption.DynamicRoadEventType.OwnedDisruptionAck.toString)
      case _: org.interscity.htc.model.disruption.CheckDisruptedTraversal => disruptionHandler.check(event)
      case d: EnterLinkData        => handleEnterLink(event, d)
      case d: LeaveLinkData        => handleLeaveLink(event, d)
      case d: LinkAccessData       =>
        if (!microSchedulingHandler.forwardNodeAccess(d)) vehicleFlowHandler.forwardNodeAccess(d)
      case d: PermitRevokeData     => vehicleFlowHandler.revokePermit(event.actorRefId, event.shardRefId, d)
      case _: SubscribeMicroBoundaryData => followingHandler.subscribe(event.actorRefId, event.shardRefId)
      case d: MicroBoundaryUpdateData => followingHandler.receive(event.actorRefId, d.snapshot)
      case d: LinkSignalStateData =>
        // The tick-t MICRO batch integrates (t-1, t]; a phase effective at t governs the next interval.
        def applyMovement(target: Long,lanes: List[Int],phase: TrafficSignalPhaseStateEnum): Unit = {
          val old=state.signalControls.find(s => s.targetLinkId == target && s.laneIds == lanes)
            .getOrElse(model.mobility.entity.state.model.LinkMovementSignal(target,lanes))
          val updated=old.copy(phase=phase,
            previousPhase=if (event.tick == old.effectiveTick) old.previousPhase else old.phase,effectiveTick=event.tick)
          state=state.copy(signalControls=state.signalControls.filterNot(s => s.targetLinkId == target && s.laneIds == lanes) :+ updated)
        }
        d.targetLinkId match {
          case Some(target) => applyMovement(target,d.laneIds,d.phase)
          case None =>
            if (event.tick != signalAtExitSinceTick) previousSignalAtExit = signalAtExit
            signalAtExitSinceTick = event.tick
            signalAtExit = Some(d.phase)
        }
        d.updates.foreach(change => applyMovement(change.targetLinkId,change.laneIds,change.phase))

      case _ =>
        logWarn(s"Event not handled: ${event.data.getClass.getSimpleName}")
    }

  /** Handles spontaneous (time-triggered) events for MICRO mode simulation.
    *
    * In MICRO mode:
    *   - Executes sub-tick simulation for all vehicles
    *   - Schedules next tick if vehicles remain
    *   - Stops scheduling when link is empty
    *
    * In MESO mode: process disruption boundaries and any Link-owned exits.
    *
    * @param event
    *   Spontaneous event from time manager
    */
  override protected def actSpontaneous(event: SpontaneousEvent): Unit = {
    val nextDisruption = disruptionHandler.onTick()
    spatialRoadHandler.syncVehicles()
    val nextSpatial = if (state.spatial.nonEmpty) spatialWalkingHandler.onTick() else None
    val nextExit = vehicleFlowHandler.answerDueExits()
    def finishMerged(next: Option[Tick]): Unit =
      onFinishSpontaneous((next ++ nextExit ++ nextDisruption ++ nextSpatial).minOption)
    // logInfo(s"[LINK] actSpontaneous tick=$currentTick id=$getEntityId =${state.isMicroMode} vehicles=${if (state.isMicroMode) state.totalVehiclesInMicro else 0}")
    if (state.mesoCapacity.nonEmpty) {
      finishMerged(mesoCapacityHandler.onTick())
      return
    }
    if (!state.isMicroMode) {
      microTickScheduled = false
      finishMerged(None)
      return
    }

    if (state.pendingMicroEntries.nonEmpty) {
      metricsReporter.ensureSummaryTick(currentTick)
      vehicleFlowHandler.drainMicroEntries()
    }
    val vehicleCount = state.totalVehiclesInMicro
    val hasVehicles = vehicleCount > 0

    if (!hasVehicles) {
      emptyGraceTick += 1
      if (emptyGraceTick <= MICRO_GRACE_TICKS) {
        finishMerged(Some(currentTick + 1))
      } else {
        emptyGraceTick = 0
        microTickScheduled = false
        metricsReporter.flushSummaryWindow(currentTick)
        finishMerged(None)
      }
      return
    }

    emptyGraceTick = 0
    microTickScheduled = true
    microSimHandler.handleGlobalTick(currentTick)
    spatialRoadHandler.syncVehicles()
    followingHandler.publish()

    val hasVehiclesAfterTick = state.totalVehiclesInMicro > 0 || state.pendingMicroEntries.nonEmpty
    if (hasVehiclesAfterTick) {
      microTickScheduled = true
      emptyGraceTick = 0
      finishMerged(Some(currentTick + 1))
    } else {
      emptyGraceTick += 1
      if (emptyGraceTick <= MICRO_GRACE_TICKS) {
        finishMerged(Some(currentTick + 1))
      } else {
        emptyGraceTick = 0
        microTickScheduled = false
        metricsReporter.flushSummaryWindow(currentTick)
        finishMerged(None)
      }
    }
  }

  private def handleEnterLink(event: ActorInteractionEvent, data: EnterLinkData): Unit = {
    require(state.spatial.isEmpty || state.spatial.exists(_.config.road.nonEmpty),
      "vehicles cannot enter an exclusive spatial pedestrian link")
    if (state.spatial.exists(_.config.road.nonEmpty)) {
      require(data.actorType == model.mobility.entity.state.enumeration.ActorTypeEnum.Car && !data.mesoOriginAtEnd,
        "shared spatial roads currently support full-link Car traversals only")
    }
    if (!disruptionHandler.beforeEntry(event, data)) return
    metricsReporter.ensureSummaryTick(currentTick)
    logDebug(s"Vehicle ${event.actorRefId} entering link (mode=${state.simulationMode})")
    reportToSpecificReporter(
      linkFlowReporter,
      VehicleLinkFlowData(
        linkId = getEntityId, eventType = (if (state.mesoCapacity.nonEmpty) "entry_request" else "enter"), vehicleId = event.actorRefId.toString,
        actorType = data.actorType.toString, actorCreationType = data.actorCreationType.toString,
        vehicleCountOnLink = state.registered.size
      ),
      "vehicle_link_flow"
    )
    if (state.isMicroMode) vehicleFlowHandler.handleEnterLinkMicro(event, data)
    else if (state.mesoCapacity.nonEmpty) mesoCapacityHandler.enter(event,data)
    else {
      require(!data.mesoOriginAtEnd,"origin-end admission requires separate MESO capacity")
      vehicleFlowHandler.handleEnterLinkMeso(event,
        if (state.disruptions.nonEmpty || state.dynamicDisruptionConfig.enabled) data.copy(delegatedEntry = data.delegatedEntry.filter(_.deferReply).map(_.copy(carryRounding = false)), accessRequest = None) else data)
    }
    disruptionHandler.admitted(event)
    followingHandler.observeNextRoad(data.nextLinkId)
    followingHandler.publish()
  }

  /** Reuse normal occupancy accounting when a delegated exit needs no vehicle cleanup message. */
  private def leaveForVehicle(actorId: Long): Unit = {
    metricsReporter.ensureSummaryTick(currentTick)
    val registered = state.registered.iterator.find(_.actorId == actorId)
    if (registered.isDefined) {
      if (state.isMicroMode) SchedulingMetrics.linkTraversalsMicro.inc()
      else SchedulingMetrics.linkTraversalsMeso.inc()
    }
    reportToSpecificReporter(
      linkFlowReporter,
      VehicleLinkFlowData(
        linkId = getEntityId, eventType = "leave", vehicleId = actorId.toString,
        actorType = registered.map(_.actorType.toString).getOrElse(""),
        actorCreationType = registered.map(_.actorCreationType.toString).getOrElse(""),
        vehicleCountOnLink = math.max(0, state.registered.size - (if (registered.isDefined) 1 else 0))
      ),
      "vehicle_link_flow"
    )
    vehicleFlowHandler.leaveByLink(actorId)
    followingHandler.publish()
  }

  private def handleLeaveLink(event: ActorInteractionEvent, data: LeaveLinkData): Unit = {
    metricsReporter.ensureSummaryTick(currentTick)
    logDebug(s"Vehicle ${event.actorRefId} leaving link")
    state.microDisruptionKnowledge = state.microDisruptionKnowledge.filterNot(_.actorId == event.actorRefId)
    state.disruptedTraversals = state.disruptedTraversals.filterNot(_.actorId == event.actorRefId)
    val wasRegistered     = state.registered.containsActor(event.actorRefId)
    if (wasRegistered) {
      if (state.isMicroMode) SchedulingMetrics.linkTraversalsMicro.inc()
      else SchedulingMetrics.linkTraversalsMeso.inc()
    }
    val vehiclesRemaining = math.max(0, state.registered.size - (if (wasRegistered) 1 else 0))
    reportToSpecificReporter(
      linkFlowReporter,
      VehicleLinkFlowData(
        linkId = getEntityId, eventType = (if (state.mesoCapacity.nonEmpty) "leave_request" else "leave"), vehicleId = event.actorRefId.toString,
        actorType = data.actorType.toString, actorCreationType = data.actorCreationType.toString,
        vehicleCountOnLink = vehiclesRemaining
      ),
      "vehicle_link_flow"
    )
    if (state.mesoCapacity.nonEmpty) mesoCapacityHandler.leave(event,data)
    else vehicleFlowHandler.handleLeaveLink(event, data, wasRegistered)
    followingHandler.publish()
  }
  /** Handles link destruction on simulation termination.
    *
    * Forwards DestructEvent to all registered vehicles to ensure proper cleanup. This is critical
    * for MICRO mode where vehicles may have stopped scheduling their own events and rely on the
    * link for lifecycle management.
    *
    * @param event
    *   DestructEvent from the system
    */
  override protected def onHorizonFinalization(horizon: Tick): Unit = {
    super.onHorizonFinalization(horizon)
    metricsReporter.flushSummaryWindow(horizon + 1L)
  }

  override def onDestruct(event: DestructEvent): Unit = {
    metricsReporter.flushSummaryWindow(currentTick + 1L)
    state.registered.foreach {
      reg =>
        val shardRef = getShardRef(IdUtil.format(StringUtil.getModelClassName(reg.shardId)))
        shardRef ! EntityEnvelopeEvent(
          IdUtil.format(reg.actorId),
          DestructEvent(actorRef = self.path.toString)
        )
    }
  }
}

object Link {
  def apply(properties: Properties): Link =
    new Link(properties)
}
