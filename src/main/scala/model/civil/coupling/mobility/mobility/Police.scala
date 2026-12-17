package org.interscity.htc.model.civil.coupling.mobility.mobility

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.mobility.entity.state.{ PersonState, TripExecutionState }
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.coupling.mobility.PoliceMobilityPort
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{PoliceHandler, HarPoliceMotionHandler, HarPoliceMotionPort, HarPolicePerceptionHandler, HarPolicePerceptionPort, HarPoliceMissionSignals}
import org.interscity.htc.model.spatial.walking.*
import org.interscity.htc.model.spatial.*

class Police(properties: Properties) extends org.interscity.htc.model.mobility.actor.Person(properties) {
  override protected def internStateStrings(s: PersonState): PersonState = {
    val initialized = super.internStateStrings(s)
    val p = HarPoliceMissionSignals.initialize(initialized.civilPolice.getOrElse(PoliceState(PoliceConfig.fromConfig(
      org.interscity.htc.core.api.SimulatorSettingsRegistry.effective))), initialized.startTick)
    initialized.copy(civilPolice = Some(p.copy(harImpact = org.interscity.htc.model.civil.support.HarImpactInterning.state(p.harImpact), config = p.config.copy(har = p.config.har.map(c =>
      c.copy(team = HarTeamInterning.ref(c.team)))),
      harMissions = p.harMissions.copy(history = p.harMissions.history.map(f => f.copy(capture = f.capture.map(_.interned)))), harPerception = p.harPerception.copy(
        positions = p.harPerception.positions.map(v => v.copy(officer = HarTeamInterning.ref(v.officer))),
        pending = p.harPerception.pending.map(v => v.copy(team = HarTeamInterning.ref(v.team),
          signals = v.signals.map(r => r.copy(civilian = HarTeamInterning.ref(r.civilian)))))))))
  }
  override protected def automaticSpatialPerception: Boolean = !state.civilPolice.flatMap(_.config.har).exists(_.nativePerception)
  private lazy val nativePerception = new HarPolicePerceptionHandler(new HarPolicePerceptionPort {
    def police: PoliceState = state.civilPolice.get
    def updatePolice(s: PoliceState): Unit = state = state.copy(civilPolice = Some(s))
    def tick: Long = currentTick
    def selfRef: CivilEntityRef = CivilEntityRef(getEntityId.toLong, CivilActorClasses.police("mobility"), properties.actorType)
    def vision: Option[SpatialVisionConfig] = state.spatialVision
    def origin: Option[org.interscity.htc.model.spatial.geometry.Point2] = state.spatialActivityHold.map(_.placement.footprint.pose.position)
    def topology: SpatialTopology = perceptionTopology(state.spatialVision.get.topology)
    def queryDomain(query: SpatialDomainObservationRequest, domain: SpatialDomainRef): Unit =
      requestInteraction(domain.id, s"mobility.actor.${domain.kind}", query, SpatialPerception.RequestKind,
        HarPerceptionProtocol.domainKey(query.observationId, domain), HarPerceptionProtocol.DomainReplyKind)
    def queryCivilian(target: CivilEntityRef, query: HarObserveCivilSignal): Unit =
      requestInteraction(target.id, target.classType, query, "HarObserveCivilSignal",
        HarPerceptionProtocol.civilianKey(police.harPerception.pending.get.spatial.id, target), HarPerceptionProtocol.SignalReplyKind, target.actorType)
    def reply(team: CivilEntityRef, reply: HarOfficerObservationReply): Unit =
      sendMessageTo(team.id, team.classType, reply, HarPerceptionProtocol.OfficerReplyKind, team.actorType)
    def report(data: Map[String, Any], label: String): Unit = Police.this.report(data + ("police_id" -> getEntityId), label)
  })
  private def setMissionState(p: PoliceState): Unit = {
    val old = state.civilPolice.get.harMissions.history.headOption
    state = state.copy(civilPolice = Some(p))
    p.harMissions.history.headOption.filter(f => !old.contains(f)).foreach { f =>
      report(Map("tick" -> currentTick, "from_tick" -> f.fromTick, "police_id" -> getEntityId,
        "worker_id" -> f.capture.map(_.worker.id).getOrElse(-1L),
        "generation" -> f.capture.map(_.generation).getOrElse(0L),
        "target_id" -> f.capture.map(_.target.id).getOrElse(-1L)), "har_police_mission_changed")
    }
  }
  private def impactKey(id: Long, d: SpatialDomainRef): String = s"har-impact:$id:${d.kind}:${d.id}"
  private lazy val impacts = new org.interscity.htc.model.civil.support.HarImpactHandler(
    new org.interscity.htc.model.civil.support.HarImpactPort {
      def config = state.civilPolice.get.config.harImpact
      def hits = state.civilPolice.get.harImpact
      def updateHits(s: HarImpactState): Unit = state = state.copy(civilPolice = state.civilPolice.map(_.copy(harImpact = s)))
      def tick = currentTick
      def selfEntity = SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.police("mobility")), getEntityId.toLong)
      def available = state.spatialActivityHold.nonEmpty && !state.civilPolice.get.harMissions.planEnded
      def vision = state.spatialVision
      def topology = perceptionTopology(state.spatialVision.get.topology)
      def query(d: SpatialDomainRef, q: SpatialDomainObservationRequest): Unit = requestInteraction(d.id, s"mobility.actor.${d.kind}",
        q, SpatialPerception.RequestKind, impactKey(q.observationId, d), "HarImpactDomainReply")
      def reply(route: HarImpactRoute, response: HarPhysicalAttackReply): Unit =
        sendMessageTo(route.attacker.id, route.attacker.classType, response, "HarPhysicalAttackReply", route.attacker.actorType)
      def damaged(amount: Double): Unit = ()
      def report(data: Map[String, Any], label: String): Unit = Police.this.report(data + ("target_id" -> getEntityId), label)
    })
  private val motionKey = "har-police-motion"
  private val motionKind = SpatialWalkEventType.SpatialHoldMoveReply.toString
  private lazy val motionHandler = new HarPoliceMotionHandler(new HarPoliceMotionPort {
    def police: PoliceState = state.civilPolice.get
    def updatePolice(value: PoliceState): Unit = state = state.copy(civilPolice = Some(value))
    def tick: Long = currentTick
    def hold: Option[SpatialActivityHold] = state.spatialActivityHold
    def available: Boolean = state.tripExecution == TripExecutionState.Idle &&
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty &&
      state.disruptionRetryTick.isEmpty && state.pendingSpatialObservation.isEmpty
    def move(pending: HarPolicePendingMotion, command: MoveSpatialHold): Unit =
      requestInteraction(pending.hold.domain.id, s"mobility.actor.${pending.hold.domain.kind}", command,
        SpatialWalkEventType.SpatialWalkCommand.toString, motionKey, motionKind)
    def publish(position: org.interscity.htc.model.spatial.geometry.Point2): Unit = {
      val team = police.config.har.get.team
      val sample = HarOfficerPhysicalSample(CivilEntityRef(getEntityId.toLong,
        CivilActorClasses.police("mobility"), properties.actorType), currentTick, position)
      if (police.config.har.nonEmpty) nativePerception.position(sample)
      sendMessageTo(team.id, team.classType, HarOfficerMotionObserved(sample), "HarOfficerMotionObserved", team.actorType)
    }
    def report(data: Map[String, Any], label: String): Unit = Police.this.report(data + ("police_id" -> getEntityId), label)
  })
  override protected def validateRuntimeCapabilities(): Unit = {
    super.validateRuntimeCapabilities()
    require(state.civilPolice.flatMap(_.config.harImpact).isEmpty || (state.spatialVision.nonEmpty &&
      org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1), "HAR impact requires spatialVision and one-second ticks")
    require(!state.civilPolice.flatMap(_.config.har).exists(_.nativePerception) || state.spatialVision.nonEmpty,
      "native HAR police perception requires spatialVision")
    require(state.civilPolice.flatMap(_.config.har).isEmpty ||
      org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1,
      "HAR physical police orders require one-second ticks")
  }
  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case r: SpatialDomainObservationReply if state.civilPolice.exists(_.harImpact.pending.exists(_.id == r.observationId)) &&
        isAwaitingReply(impactKey(r.observationId, r.domain), "HarImpactDomainReply", r.requestSeq) => false
    case reply: SpatialHoldMoveReply => !isAwaitingReply(motionKey, motionKind, reply.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }
  private val actionKey = "civil-police-action"
  private val actionKind = CivilEventType.CivilArrestResult.toString

  private lazy val policePort: PoliceMobilityPort = new PoliceMobilityPort {
    def police: PoliceState = state.civilPolice.get
    def updatePolice(value: PoliceState): Unit = state = state.copy(civilPolice = Some(value))
    def tick: Long = currentTick
    def id: Long = getEntityId.toLong
    def nodeId: Option[Long] = state.currentPhysicalNodeId
    def canAct: Boolean = state.tripExecution == TripExecutionState.Idle && state.pendingRoutingDecision.isEmpty &&
      state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty && police.pendingAction.isEmpty && police.busyUntilTick.forall(_ <= tick)
    def requestArrest(request: RequestCivilArrest): Unit = {
      if (!spatialPerceptionReady) {
        updatePolice(police.copy(pendingAction = None))
        report(Map("tick" -> tick), "police_spatial_observation_unavailable")
        return
      }
      val env = police.config.environment.get
      requestInteraction(env.id, CivilActorClasses.Environment,
        request.copy(visibleEntities = spatialVisibleEntities.map(_.map(e => CivilEntityRef(e.id, e.classType)))),
        CivilEventType.RequestCivilArrest.toString,
        actionKey, actionKind, env.actorType)
    }
    def publishPresence(stationary: Boolean): Unit = {
      if (police.config.enabled)
        for (env <- police.config.environment; node <- nodeId)
          sendMessageTo(env.id, CivilActorClasses.Environment, PolicePresenceChanged(node,
            stationary && tick >= police.config.actionStartTick && tick < police.config.actionEndTick,
            available = police.busyUntilTick.forall(_ <= tick)),
            CivilEventType.PolicePresenceChanged.toString, env.actorType)
    }
    def beginPatrol(destination: Long, dwellTicks: Long): Boolean = nodeId.exists { origin =>
      val legs: Option[List[PlanElement]] = if (origin == destination) Some(Nil)
        else walkingHandler.prepareLeg(origin, destination, logWarn).map(leg => List(leg))
      legs.exists { route =>
        state = state.copy(cursor = state.cursor.copy(remaining = RemainingQueue(route :+
          Activity("civil_police_patrol", destination, Duration(dwellTicks)))))
        true
      }
    }
    def report(data: Map[String, Any], label: String): Unit = Police.this.report(data + ("police_id" -> getEntityId), label)
  }
  private lazy val policeHandler = new PoliceHandler(policePort)
  override protected def extensionWakeSuspended: Boolean = state.civilPolice.exists(p =>
    p.pendingAction.nonEmpty || p.harMotion.pending.nonEmpty)
  override protected def beforeMobilityWake(): Option[Tick] = {
    if (state.civilPolice.exists(_.harMotion.pending.nonEmpty)) {
      val p = state.civilPolice.get
      state = state.copy(civilPolice = Some(p.copy(harMotion = p.harMotion.copy(wakeSuspended = true))))
      return None
    }
    val next = policeHandler.beforeMobilityWake()
    if (!extensionWakeSuspended && policePort.canAct)
      policePort.publishPresence(stationary = next.nonEmpty)
    next
  }
  override protected def activityWakeTick(departureTick: Tick): Tick = policeHandler.activityWaiting(departureTick)
  override protected def retainPassiveAfterPlanFinished: Boolean = state.civilPolice.exists(p => p.config.har.nonEmpty || p.config.harImpact.nonEmpty)
  override protected def retainAfterPlanFinished(): Option[Tick] = {
    val next = policeHandler.planFinished()
    if (next.isEmpty && retainPassiveAfterPlanFinished) {
      state.spatialActivityHold.foreach(h => sendMessageTo(h.domain.id, s"mobility.actor.${h.domain.kind}",
        CancelSpatialWalk(h.generation), SpatialWalkEventType.SpatialWalkCommand.toString))
      val p = HarPoliceMissionSignals.record(state.civilPolice.get, None, currentTick)
      state = state.copy(spatialActivityHold = None, civilPolice = Some(p.copy(harMissions = p.harMissions.copy(planEnded = true))))
    }
    next
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
    case c: HarPhysicalAttack => impacts.requested(CivilEntityRef(event.actorRefId, event.actorClassType), c, event.seq)
    case r: SpatialDomainObservationReply if state.civilPolice.exists(_.harImpact.pending.exists(p => p.id == r.observationId &&
        p.spatial.asOfTick == r.asOfTick && p.spatial.domains.contains(r.domain) && !p.spatial.replies.exists(_.domain == r.domain))) &&
        event.actorRefId == r.domain.id && StringUtil.getModelClassName(event.actorClassType) ==
          StringUtil.getModelClassName(s"mobility.actor.${r.domain.kind}") &&
        matchesAwaitedReply(impactKey(r.observationId, r.domain), "HarImpactDomainReply", r.requestSeq) =>
      consumeAwaitedReply(impactKey(r.observationId, r.domain)); impacts.domainReplied(r)
    case query: HarObserveOfficer =>
      nativePerception.requested(CivilEntityRef(event.actorRefId, event.actorClassType,
        org.interscity.htc.core.enumeration.CreationTypeEnum.valueOf(event.actorType)), query, event.seq)
    case reply: SpatialDomainObservationReply if state.civilPolice.exists(_.harPerception.pending.nonEmpty) =>
      state.civilPolice.flatMap(_.harPerception.pending).filter { p =>
        !p.queryingCivilians && p.spatial.id == reply.observationId && p.spatial.asOfTick == reply.asOfTick &&
          p.spatial.domains.contains(reply.domain) && !p.spatial.replies.exists(_.domain == reply.domain) &&
          event.actorRefId == reply.domain.id && StringUtil.getModelClassName(event.actorClassType) ==
            StringUtil.getModelClassName(s"mobility.actor.${reply.domain.kind}") &&
          matchesAwaitedReply(HarPerceptionProtocol.domainKey(p.spatial.id, reply.domain), HarPerceptionProtocol.DomainReplyKind, reply.requestSeq)
      }.foreach { p =>
        consumeAwaitedReply(HarPerceptionProtocol.domainKey(p.spatial.id, reply.domain))
        nativePerception.domainReplied(reply)
      }
    case reply: HarCivilSignalReply =>
      val source = HarTeamInterning.ref(CivilEntityRef(event.actorRefId, event.actorClassType))
      state.civilPolice.flatMap(_.harPerception.pending).filter { p =>
        p.queryingCivilians && p.spatial.asOfTick == reply.asOfTick &&
          HarTeamInterning.ref(reply.civilian).key == source.key &&
          p.visible.exists(v => HarTeamInterning.ref(CivilEntityRef(v.entity.id, v.entity.classType)).key == source.key) &&
          !p.signals.exists(r => HarTeamInterning.ref(r.civilian).key == source.key) &&
          matchesAwaitedReply(HarPerceptionProtocol.civilianKey(p.spatial.id, source), HarPerceptionProtocol.SignalReplyKind, reply.requestSeq)
      }.foreach { p =>
        consumeAwaitedReply(HarPerceptionProtocol.civilianKey(p.spatial.id, source))
        nativePerception.civilianReplied(reply)
      }

    case query: HarObservePoliceMission =>
      replyInteraction(event, HarPoliceMissionSignals.reply(state.civilPolice.get,
        CivilEntityRef(getEntityId.toLong, CivilActorClasses.police("mobility"), properties.actorType),
        CivilEntityRef(event.actorRefId, event.actorClassType), query, event.seq, currentTick), "HarPoliceMissionReply")
    case ended: HarOfficerMissionEnded =>
      setMissionState(HarPoliceMissionSignals.ended(state.civilPolice.get,
        CivilEntityRef(event.actorRefId, event.actorClassType), ended, currentTick))
    case order: HarOfficerOrder =>
      if (motionHandler.ordered(HarTeamInterning.ref(CivilEntityRef(event.actorRefId, event.actorClassType)), order)) {
        val p = state.civilPolice.get
        setMissionState(HarPoliceMissionSignals.record(p,
          if (p.harMissions.planEnded) None else order.capture, currentTick))
      }
    case reply: SpatialHoldMoveReply =>
      state.civilPolice.flatMap(_.harMotion.pending).filter { p =>
        event.actorRefId == p.hold.domain.id &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(s"mobility.actor.${p.hold.domain.kind}") &&
          reply.generation == p.hold.generation && reply.motionId == p.motionId && reply.tick == currentTick &&
          reply.distanceMeters.isFinite && reply.distanceMeters >= 0 &&
          reply.placement.forall(q => q.entity == p.hold.placement.entity && q.revision >= p.hold.placement.revision) &&
          matchesAwaitedReply(motionKey, motionKind, reply.requestSeq)
      }.foreach { p =>
        consumeAwaitedReply(motionKey)
        for (held <- state.spatialActivityHold if held.domain == p.hold.domain && held.generation == p.hold.generation;
             placement <- reply.placement) {
          state = state.copy(spatialActivityHold = Some(held.copy(placement = placement)),
            totalDistanceTraveled = state.totalDistanceTraveled +
              (if (reply.status == SpatialWalkStatus.Holding) reply.distanceMeters else 0))
        }
        motionHandler.completed(reply)
        val police = state.civilPolice.get
        if (police.harMotion.wakeSuspended && police.harMotion.pending.isEmpty) {
          state = state.copy(civilPolice = Some(police.copy(harMotion = police.harMotion.copy(wakeSuspended = false))))
          onFinishSpontaneous(Some(Math.addExact(currentTick, 1)))
        }
      }
    case result: CivilArrestResult =>
      val p = state.civilPolice.get
      if (p.config.environment.exists(_.id == event.actorRefId) &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment) &&
          p.pendingAction.exists(_.requestId == result.requestId) && matchesAwaitedReply(actionKey, actionKind, result.requestSeq)) {
        consumeAwaitedReply(actionKey)
        state = state.copy(civilPolice = Some(p.copy(pendingAction = None)))
        onFinishSpontaneous(Some(policeHandler.outcomeReceived(result.outcome)))
      }
    case _ => super.actInteractWith(event)
  }
}
