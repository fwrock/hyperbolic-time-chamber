package org.interscity.htc.model.civil.coupling.mobility.mobility

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.{ CivilPlanContinuation, PersonState, TripExecutionState }
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{CivilianHandler, HarCivilCaptureHandler, HarCivilCapturePort, HarRuntimeHandler, HarRuntimePort, HarRetreatHandler, HarRetreatPort}
import org.interscity.htc.model.spatial.walking.*

class Civilian(properties: Properties) extends org.interscity.htc.model.mobility.actor.Person(properties) {
  override protected def internStateStrings(s: PersonState): PersonState = {
    val initialized = super.internStateStrings(s)
    val civil = initialized.civil.getOrElse(CivilState(CivilConfig.fromConfig(org.interscity.htc.core.api.SimulatorSettingsRegistry.effective)))
    civil.config.harRuntime.foreach(c => require(civil.harState.forall(_.config == c.individual),
      "initial HAR state must use the runtime individual configuration"))
    civil.config.validatePlan(initialized.originalPlan.exists(_.isInstanceOf[PrivateVehicleLeg]))
    initialized.copy(civil = Some(org.interscity.htc.model.civil.support.HarCivilSignals.refresh(
      HarCivilCaptureInterning.civil(civil.initialized(getEntityId.toLong)), initialized.startTick)))
  }

  private def remaining(queue: RemainingQueue): List[PlanElement] =
    queue.dequeue.fold(List.empty[PlanElement]) { case (head, tail) => head :: remaining(tail) }

  protected def civilSpatialTopology(config: org.interscity.htc.model.spatial.walking.SpatialLinkConfig):
    org.interscity.htc.model.spatial.SpatialTopology =
    org.interscity.htc.model.spatial.walking.SpatialTopologyResources.get(
      org.interscity.htc.core.change.ChangeRuntime(context.system).current, config)

  override protected def validateRuntimeCapabilities(): Unit = {
    super.validateRuntimeCapabilities()
    require(state.civil.flatMap(_.config.harRuntime).isEmpty ||
      (state.spatialVision.nonEmpty && org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1),
      "HAR runtime requires spatialVision and one-second ticks")
    require(state.civil.flatMap(_.config.harCapture).isEmpty ||
      org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1,
      "HAR physical capture requires one-second ticks")
    state.civil.flatMap(_.config.harRuntime).flatMap(_.surround).foreach { c =>
      val vision = state.spatialVision.get
      val grid = perceptionTopology(vision.topology).grid
      require(vision.rangeMeters >= c.probeDistanceMeters + math.sqrt(2) * grid.cellSizeMeters,
        "HAR surround vision must cover the probes and intersecting police cells")
    }
    state.civil.flatMap(_.config.spatialWalking).foreach { config =>
      require(org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1,
        "civil physical walking requires one-second ticks")
      require(config.speedMetersPerSecond >= civilSpatialTopology(config.topology).grid.cellSizeMeters,
        "civil physical walking speed must bridge adjacent cells in one tick")
    }
  }

  private def walkTo(destination: Long, hold: Boolean = false): Option[List[PlanElement]] =
    state.currentPhysicalNodeId.flatMap { origin =>
      state.civil.get.config.spatialWalking match {
        case None =>
          if (origin == destination) Some(Nil)
          else walkingHandler.prepareLeg(origin, destination, logWarn).map(leg => List(leg))
        case Some(config) =>
          val leg = if (origin == destination) Some(WalkLeg(origin, destination, Some(Nil)))
            else walkingHandler.prepareLeg(origin, destination, logWarn)
          leg.flatMap { native =>
            org.interscity.htc.model.civil.support.CivilSpatialWalking.route(civilSpatialTopology(config.topology), config,
              origin, destination, native.precomputedRoute.get.toVector,
              state.spatialActivityHold.map(_.placement.footprint.pose.position), hold, anchorKey = getEntityId.toLong)
              .map(route => List(native.copy(spatial = Some(route))))
          }
      }
    }

  private val attackKey = "har-physical-attack"
  private lazy val attackHandler = new org.interscity.htc.model.civil.support.HarAttackHandler(
    new org.interscity.htc.model.civil.support.HarAttackPort {
      def civil = state.civil.get
      def updateCivil(s: CivilState): Unit = state = state.copy(civil = Some(s))
      def tick = currentTick
      def origin = state.lastSpatialObservation.filter(o => o.asOfTick == currentTick - 1)
        .map(_.origin).orElse(state.spatialActivityHold.map(_.placement.footprint.pose.position))
      def available = state.tripExecution == TripExecutionState.Idle && state.pendingSpatialObservation.isEmpty &&
        civil.harRetreat.pending.isEmpty && civil.harAttack.pending.isEmpty && civil.pendingSiteMotion.isEmpty && civil.detention.isEmpty
      def request(p: HarAttackPending): Unit = requestInteraction(p.target.id, p.target.classType, p.command,
        "HarPhysicalAttack", attackKey, "HarPhysicalAttackReply", p.target.actorType)
      def report(data: Map[String, Any], label: String): Unit = Civilian.this.report(data + ("person_id" -> getEntityId), label)
    })
  private val retreatKey = "har-retreat-motion"
  private val retreatKind = SpatialWalkEventType.SpatialHoldMoveReply.toString
  override protected def spatialPerceptionOrigin(held: SpatialActivityHold): org.interscity.htc.model.spatial.geometry.Point2 =
    state.civil.flatMap(_.harRetreat.lastReceipt).filter(r => r.tick == currentTick && r.pending.issuedTick == currentTick - 1 &&
      r.pending.hold.generation == held.generation && r.pending.hold.domain == held.domain)
      .map(_.pending.hold.placement.footprint.pose.position).getOrElse(super.spatialPerceptionOrigin(held))
  private lazy val retreatHandler = new HarRetreatHandler(new HarRetreatPort {
    def civil: CivilState = state.civil.get
    def updateCivil(s: CivilState): Unit = state = state.copy(civil = Some(s))
    def tick: Long = currentTick
    def hold: Option[SpatialActivityHold] = state.spatialActivityHold
    def observation: Option[org.interscity.htc.model.spatial.SpatialObservation] = state.lastSpatialObservation
    def available: Boolean = state.tripExecution == TripExecutionState.Idle && state.pendingRoutingDecision.isEmpty &&
      state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty && state.pendingSpatialObservation.isEmpty
    def owns(target: org.interscity.htc.model.spatial.geometry.Point2, domain: org.interscity.htc.model.spatial.SpatialDomainRef): Boolean =
      state.spatialVision.exists(c => perceptionTopology(c.topology).cellAt(target).exists(_.owner == domain))
    def move(pending: HarRetreatPending, command: MoveSpatialHold): Unit =
      requestInteraction(pending.hold.domain.id, s"mobility.actor.${pending.hold.domain.kind}", command,
        SpatialWalkEventType.SpatialWalkCommand.toString, retreatKey, retreatKind)
    def report(data: Map[String, Any], label: String): Unit = Civilian.this.report(data + ("person_id" -> getEntityId), label)
  })
  private def harEligible: Boolean = state.civil.exists(c => c.config.harRuntime.nonEmpty &&
    (!c.config.enabled || c.phase == ParticipationPhase.Present))
  private def harSignalKey(at: Long, target: CivilEntityRef): String = s"har-runtime:$at:${target.key}"
  private def harPoliceKey(at: Long, target: CivilEntityRef): String = s"har-runtime-police:$at:${target.key}"
  private lazy val harRuntime = new HarRuntimeHandler(new HarRuntimePort {
    def civil: CivilState = state.civil.get
    def updateCivil(s: CivilState): Unit = state = state.copy(civil = Some(s))
    def tick: Long = currentTick
    def eligible: Boolean = harEligible
    def physicalReady: Boolean = state.spatialActivityHold.nonEmpty && state.tripExecution == TripExecutionState.Idle &&
      civil.pendingSiteMotion.isEmpty && civil.detention.isEmpty && civil.harCapture.pending.isEmpty
    def observation: Option[org.interscity.htc.model.spatial.SpatialObservation] = state.lastSpatialObservation
    def query(target: CivilEntityRef, request: HarObserveCivilSignal): Unit =
      requestInteraction(target.id, target.classType, request, "HarObserveCivilSignal",
        harSignalKey(request.asOfTick, target), HarPerceptionProtocol.SignalReplyKind, target.actorType)
    override def selfRef: CivilEntityRef = CivilEntityRef(getEntityId.toLong, CivilActorClasses.civilian("mobility"), properties.actorType)
    override def queryPolice(target: CivilEntityRef, request: HarObservePoliceMission): Unit =
      requestInteraction(target.id, target.classType, request, "HarObservePoliceMission",
        harPoliceKey(request.asOfTick, target), "HarPoliceMissionReply", target.actorType)
    override def surround(observation: org.interscity.htc.model.spatial.SpatialObservation): HarSurroundObservation =
      org.interscity.htc.model.civil.support.HarSurroundPolicy.observe(civil.config.harRuntime.get.surround.get,
        observation, perceptionTopology(state.spatialVision.get.topology))
    def completed(): Unit = {
      refreshHarSignals()
      val queued = civil.harRuntime.deferredCaptures
      updateCivil(civil.copy(harRuntime = civil.harRuntime.copy(deferredCaptures = Vector.empty)))
      queued.foreach(r => captureHandler.requested(r.source, r.command, r.requestSeq))
      if (civil.harCapture.pending.nonEmpty || civil.harCapture.captured.nonEmpty) onFinishSpontaneous(None)
      else continueObservedWake()
    }
    def report(data: Map[String, Any], label: String): Unit = Civilian.this.report(data + ("person_id" -> getEntityId), label)
  })
  private val captureRegistryKey = "har-civil-registry"
  private val captureRegistryKind = "HarCaptureRegistryReply"
  private val captureReleaseKey = "har-civil-release"
  private val captureReleaseKind = SpatialWalkEventType.SpatialWalkReply.toString
  private lazy val captureHandler = new HarCivilCaptureHandler(new HarCivilCapturePort {
    def civil: CivilState = state.civil.get
    def updateCivil(s: CivilState): Unit = state = state.copy(civil = Some(s))
    def selfRef: CivilEntityRef = CivilEntityRef(getEntityId.toLong, CivilActorClasses.civilian("mobility"), properties.actorType)
    def tick: Long = currentTick
    def hold: Option[SpatialActivityHold] = state.spatialActivityHold
    def available: Boolean = state.tripExecution == TripExecutionState.Idle &&
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty &&
      state.pendingSpatialObservation.isEmpty && civil.pendingPerception.isEmpty && civil.pendingSiteMotion.isEmpty && civil.detention.isEmpty && civil.harRuntime.pending.isEmpty && civil.harRetreat.pending.isEmpty && civil.harAttack.pending.isEmpty &&
      (civil.config.harRuntime.isEmpty || !Set(HarRuntimePhase.Suspended, HarRuntimePhase.Completed)(civil.harRuntime.phase))
    def requestRegistry(message: AnyRef, commit: Boolean): Unit = {
      val env = civil.config.harCapture.get.registry
      requestInteraction(env.id, CivilActorClasses.Environment, message, message.getClass.getSimpleName,
        captureRegistryKey, captureRegistryKind, env.actorType)
    }
    def release(held: SpatialActivityHold): Unit =
      requestInteraction(held.domain.id, s"mobility.actor.${held.domain.kind}", CancelSpatialWalk(held.generation),
        SpatialWalkEventType.SpatialWalkCommand.toString, captureReleaseKey, captureReleaseKind)
    def clearHold(): Unit = state = state.copy(spatialActivityHold = None)
    def reply(route: HarCaptureReplyRoute, reply: HarCaptureReply): Unit =
      sendMessageTo(route.worker.id, route.worker.classType, reply, "HarCaptureReply", route.worker.actorType)
    def finished(captured: Boolean): Unit = {
      val c = state.civil.get
      val suspended = c.harCapture.wakeSuspended
      state = state.copy(civil = Some(c.copy(harCapture = c.harCapture.copy(wakeSuspended = false))))
      if (captured) {
        civilPort.publishPresence(stationary = false)
        onFinishSpontaneous(None)
      } else if (suspended) onFinishSpontaneous(Some(Math.addExact(currentTick, 1)))
    }
    def report(data: Map[String, Any], label: String): Unit = Civilian.this.report(data + ("person_id" -> getEntityId), label)
  })
  override def actSpontaneous(event: SpontaneousEvent): Unit = try {
    val capture = Option(state).flatMap(_.civil).map(_.harCapture)
    if (capture.exists(c => c.pending.nonEmpty || c.captured.nonEmpty)) {
      if (capture.exists(_.pending.nonEmpty)) {
        val c = state.civil.get
        state = state.copy(civil = Some(c.copy(harCapture = c.harCapture.copy(wakeSuspended = true))))
      }
      onFinishSpontaneous(None)
    } else if (state.civil.exists(c => c.harRetreat.pending.nonEmpty || c.harAttack.pending.nonEmpty)) onFinishSpontaneous(None)
    else super.actSpontaneous(event)
  } finally refreshHarSignals()
  private def refreshHarSignals(): Unit = state.civil.foreach { c =>
    state = state.copy(civil = Some(org.interscity.htc.model.civil.support.HarCivilSignals.refresh(c, currentTick)))
  }
  private val siteMoveKey = "civil-site-motion"
  private val siteMoveKind = org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialHoldMoveReply.toString

  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case reply: HarPhysicalAttackReply => !isAwaitingReply(attackKey, "HarPhysicalAttackReply", reply.requestSeq)
    case reply: HarPoliceMissionReply =>
      !isAwaitingReply(harPoliceKey(reply.asOfTick, HarTeamInterning.ref(reply.officer)), "HarPoliceMissionReply", reply.requestSeq)
    case reply: HarCivilSignalReply =>
      !isAwaitingReply(harSignalKey(reply.asOfTick, HarTeamInterning.ref(reply.civilian)), HarPerceptionProtocol.SignalReplyKind, reply.requestSeq)
    case reply: HarCaptureRegistryReply => !isAwaitingReply(captureRegistryKey, captureRegistryKind, reply.requestSeq)
    case reply: SpatialWalkReply if state.civil.exists(_.harCapture.pending.nonEmpty) =>
      !isAwaitingReply(captureReleaseKey, captureReleaseKind, reply.requestSeq)
    case reply: org.interscity.htc.model.spatial.walking.SpatialHoldMoveReply =>
      !isAwaitingReply(siteMoveKey, siteMoveKind, reply.requestSeq) && !isAwaitingReply(retreatKey, retreatKind, reply.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }

  private val perceptionKey = "civil-neighborhood"
  private val perceptionKind = CivilEventType.CivilNeighborhoodObserved.toString

  private lazy val civilPort: CivilMobilityPort = new CivilMobilityPort {
    def civil: CivilState = state.civil.get
    def updateCivil(value: CivilState): Unit = state = state.copy(civil = Some(value))
    def tick: Long = currentTick
    def canChangeActivity: Boolean = state.tripExecution == TripExecutionState.Idle &&
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty &&
      civil.pendingPerception.isEmpty && civil.pendingSiteMotion.isEmpty && civil.detention.isEmpty && civil.harRuntime.pending.isEmpty
    def nodeId: Option[Long] = state.currentPhysicalNodeId
    private def at(kind: String): Boolean = state.cursor.executed.lastOption.exists {
      case a: Activity => a.activityType == kind
      case _ => false
    }
    def atParticipation: Boolean = at("civil_participation")
    def atReturn: Boolean = at("civil_return")

    def depart(destination: Long, duration: Long): Boolean = {
      val current = state.cursor.executed.lastOption.collect { case a: Activity => a }
      (current, walkTo(destination, hold = true)) match {
        case (Some(activity), Some(legs)) =>
          val tail = remaining(state.cursor.remaining)
          val resume = if (civil.routineFinished) Nil else civil.config.resumePolicy match {
            case CivilResumePolicy.InterruptedActivity =>
              activity.copy(endTime = AtTick(civil.mobilityWakeTick.getOrElse(Math.addExact(tick, 1L)))) :: tail
            case CivilResumePolicy.NextActivity => tail.dropWhile(!_.isInstanceOf[Activity])
          }
          val returnNode = resume.collectFirst { case a: Activity => a.nodeId }.getOrElse(activity.nodeId)
          state = state.copy(civilContinuation = Some(CivilPlanContinuation(returnNode, resume)),
            cursor = state.cursor.copy(remaining = RemainingQueue(legs :+
              Activity("civil_participation", destination, civil.config.eventEndTick.map(AtTick.apply).getOrElse(Duration(duration)), eventId = civil.config.eventId))))
          true
        case _ => false
      }
    }

    override def moveAtSite(target: org.interscity.htc.model.spatial.geometry.Point2, motionId: Long): Boolean = {
      val prepared = for {
        held <- state.spatialActivityHold
        config <- civil.config.spatialWalking
        if atParticipation && held.domain == org.interscity.htc.model.spatial.SpatialDomainRef(
          org.interscity.htc.model.spatial.SpatialDomainKind.Node, nodeId.get)
      } yield (held, config)
      prepared.exists { case (held, config) =>
        val pending = CivilPendingSiteMotion(held.domain, held.generation, motionId, target, held.placement.revision)
        updateCivil(civil.copy(pendingSiteMotion = Some(pending)))
        requestInteraction(held.domain.id, s"mobility.actor.${held.domain.kind}",
          org.interscity.htc.model.spatial.walking.MoveSpatialHold(held.generation, motionId, held.placement.revision,
            target, config.speedMetersPerSecond),
          org.interscity.htc.model.spatial.walking.SpatialWalkEventType.SpatialWalkCommand.toString, siteMoveKey, siteMoveKind)
        true
      }
    }

    def returnToRoutine(): Boolean = state.civilContinuation.exists { saved =>
      walkTo(saved.returnNodeId) match {
        case Some(legs) =>
          state = state.copy(cursor = state.cursor.copy(remaining = RemainingQueue(legs :+
            Activity("civil_return", saved.returnNodeId, Duration(1L)))))
          true
        case None => false
      }
    }

    def restoreRoutine(): Unit = {
      val saved = state.civilContinuation.get
      state = state.copy(cursor = state.cursor.copy(remaining = RemainingQueue(saved.remaining)), civilContinuation = None)
    }

    override def canDetain: Boolean = state.tripExecution == TripExecutionState.Idle &&
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty &&
      civil.pendingSiteMotion.isEmpty && state.pendingSpatialObservation.isEmpty
    override def cancelCivilPerception(): Unit = consumeAwaitedReply(perceptionKey)
    override def scheduleCivilWake(tick: Long): Unit = scheduleEvent(tick)
    override def notifyCustodyReleased(arrestId: String): Unit =
      civil.config.environment.foreach(env => sendMessageTo(env.id, CivilActorClasses.Environment,
        CivilCustodyReleased(arrestId), CivilEventType.CivilCustodyReleased.toString, env.actorType))

    override def requestObservation(): Unit = {
      if (!spatialPerceptionReady) {
        updateCivil(civil.copy(nextEvaluationTick = Some(Math.addExact(tick, civil.config.evaluationIntervalTicks))))
        report(Map("tick" -> tick), "civil_spatial_observation_unavailable")
        return
      }
      val env = civil.config.environment.get
      val request = Math.addExact(civil.perceptionRequestId, 1L)
      val node = nodeId.get
      updateCivil(civil.copy(perceptionRequestId = request,
        pendingPerception = Some(CivilPendingPerception(request, node, tick))))
      requestInteraction(env.id, CivilActorClasses.Environment, ObserveCivilNeighborhood(request, node,
          spatialVisibleEntities.map(_.map(e => CivilEntityRef(e.id, e.classType))), includeLemos = civil.config.behavior == CivilBehaviorKind.Lemos2015),
        CivilEventType.ObserveCivilNeighborhood.toString, perceptionKey, perceptionKind, env.actorType)
    }

    override def publishPresence(stationary: Boolean): Unit = {
      if (civil.config.enabled && civil.config.environment.nonEmpty)
        for (env <- civil.config.environment; node <- nodeId)
          sendMessageTo(env.id, CivilActorClasses.Environment,
            CivilPresenceChanged(node, civil.status, stationary, civil.phase, civil.config.behavior),
            CivilEventType.CivilPresenceChanged.toString, env.actorType)
    }

    def report(data: Map[String, Any], label: String): Unit =
      Civilian.this.report(data + ("person_id" -> getEntityId), label)
  }
  private lazy val civilHandler = new CivilianHandler(civilPort)

  override protected def extensionWakeSuspended: Boolean = state.civil.exists(c => c.pendingPerception.nonEmpty || c.pendingSiteMotion.nonEmpty || c.harRuntime.pending.nonEmpty || c.harRetreat.pending.nonEmpty || c.harAttack.pending.nonEmpty)

  override protected def beforeMobilityWake(): Option[Tick] = {
    if (state.civil.exists(_.config.harRuntime.nonEmpty)) harRuntime.beforeWake()
    if (state.civil.exists(_.harRuntime.pending.nonEmpty)) return None
    if (state.civil.exists(_.config.harRuntime.flatMap(_.attack).nonEmpty) && attackHandler.attempt()) return None
    if (state.civil.exists(_.config.harRuntime.exists(c => c.retreat.nonEmpty || c.flocking.nonEmpty || c.attack.nonEmpty)) && retreatHandler.attempt()) return None
    val native = civilHandler.beforeMobilityWake()
    val next = if (state.civil.exists(_.config.harRuntime.nonEmpty)) harRuntime.schedule(native) else native
    if (next.isEmpty && !extensionWakeSuspended && civilPort.canChangeActivity)
      civilPort.publishPresence(stationary = false)
    next
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit = try { event.data match {
    case r: HarPhysicalAttackReply =>
      state.civil.flatMap(_.harAttack.pending).filter { p =>
        event.actorRefId == p.target.id && StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(p.target.classType) &&
          r.sequence == p.command.sequence && r.asOfTick == p.command.asOfTick &&
          matchesAwaitedReply(attackKey, "HarPhysicalAttackReply", r.requestSeq)
      }.foreach { _ =>
        consumeAwaitedReply(attackKey); attackHandler.replied(r); continueObservedWake()
      }
    case reply: HarPoliceMissionReply =>
      val source = HarTeamInterning.ref(CivilEntityRef(event.actorRefId, event.actorClassType))
      state.civil.flatMap(_.harRuntime.pending).filter { p =>
        reply.asOfTick == p.observation.asOfTick && HarTeamInterning.ref(reply.officer).key == source.key &&
          p.police.exists(_.key == source.key) && !p.missions.exists(_.officer.key == source.key) &&
          matchesAwaitedReply(harPoliceKey(reply.asOfTick, source), "HarPoliceMissionReply", reply.requestSeq)
      }.foreach { _ =>
        consumeAwaitedReply(harPoliceKey(reply.asOfTick, source))
        harRuntime.missionReplied(reply)
      }
    case reply: HarCivilSignalReply =>
      val source = HarTeamInterning.ref(CivilEntityRef(event.actorRefId, event.actorClassType))
      state.civil.flatMap(_.harRuntime.pending).filter { p =>
        reply.asOfTick == p.observation.asOfTick && HarTeamInterning.ref(reply.civilian).key == source.key &&
          p.civilians.exists(_.key == source.key) && !p.replies.exists(r => HarTeamInterning.ref(r.civilian).key == source.key) &&
          matchesAwaitedReply(harSignalKey(reply.asOfTick, source), HarPerceptionProtocol.SignalReplyKind, reply.requestSeq)
      }.foreach { _ =>
        consumeAwaitedReply(harSignalKey(reply.asOfTick, source))
        harRuntime.replied(reply)
      }
    case query: HarObserveCivilSignal =>
      refreshHarSignals()
      replyInteraction(event, org.interscity.htc.model.civil.support.HarCivilSignals.reply(state.civil.get,
        CivilEntityRef(getEntityId.toLong, CivilActorClasses.civilian("mobility"), properties.actorType),
        CivilEntityRef(event.actorRefId, event.actorClassType), query, event.seq, currentTick), HarPerceptionProtocol.SignalReplyKind)
    case command: HarConfirmCapture if state.civil.exists(_.harRuntime.pending.nonEmpty) =>
      val source = HarTeamInterning.ref(CivilEntityRef(event.actorRefId, event.actorClassType,
        org.interscity.htc.core.enumeration.CreationTypeEnum.valueOf(event.actorType)))
      val c = state.civil.get
      val queued = HarRuntimeDeferredCapture(source, command, event.seq)
      if (c.harRuntime.deferredCaptures.contains(queued)) ()
      else if (c.harRuntime.deferredCaptures.size >= 8)
        replyInteraction(event, HarCaptureReply(event.seq, command.claim.generation, HarCaptureResult.Busy), "HarCaptureReply")
      else state = state.copy(civil = Some(c.copy(harRuntime = c.harRuntime.copy(
        deferredCaptures = c.harRuntime.deferredCaptures :+ queued))))
    case command: HarConfirmCapture =>
      captureHandler.requested(CivilEntityRef(event.actorRefId, event.actorClassType,
        org.interscity.htc.core.enumeration.CreationTypeEnum.valueOf(event.actorType)), command, event.seq)
    case reply: HarCaptureRegistryReply =>
      state.civil.flatMap(_.harCapture.pending).filter { p =>
        state.civil.get.config.harCapture.exists(_.registry.id == event.actorRefId) &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment) &&
          reply.generation == p.command.claim.generation &&
          reply.commit == (p.phase == HarCivilCapturePhase.Committing) && p.phase != HarCivilCapturePhase.Releasing &&
          matchesAwaitedReply(captureRegistryKey, captureRegistryKind, reply.requestSeq)
      }.foreach { _ =>
        consumeAwaitedReply(captureRegistryKey)
        captureHandler.registryReplied(reply)
      }
    case reply: SpatialWalkReply if state.civil.exists(_.harCapture.pending.nonEmpty) =>
      state.civil.flatMap(_.harCapture.pending).filter { p =>
        p.phase == HarCivilCapturePhase.Releasing && event.actorRefId == p.hold.domain.id &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(s"mobility.actor.${p.hold.domain.kind}") &&
          reply.generation == p.hold.generation && reply.tick == currentTick &&
          matchesAwaitedReply(captureReleaseKey, captureReleaseKind, reply.requestSeq)
      }.foreach { _ =>
        consumeAwaitedReply(captureReleaseKey)
        captureHandler.released(reply)
      }

    case reply: SpatialHoldMoveReply if state.civil.exists(_.harRetreat.pending.nonEmpty) =>
      state.civil.flatMap(_.harRetreat.pending).filter { p =>
        event.actorRefId == p.hold.domain.id && StringUtil.getModelClassName(event.actorClassType) ==
          StringUtil.getModelClassName(s"mobility.actor.${p.hold.domain.kind}") && reply.generation == p.hold.generation &&
          reply.motionId == p.motionId && reply.tick == currentTick && reply.tick == p.issuedTick + 1 &&
          reply.distanceMeters.isFinite && reply.distanceMeters >= 0 &&
          reply.placement.forall(q => q.entity == p.hold.placement.entity && q.revision >= p.hold.placement.revision) &&
          matchesAwaitedReply(retreatKey, retreatKind, reply.requestSeq)
      }.foreach { p =>
        consumeAwaitedReply(retreatKey)
        for (held <- state.spatialActivityHold if held.generation == p.hold.generation && held.domain == p.hold.domain;
             placement <- reply.placement) {
          state = state.copy(spatialActivityHold = Some(held.copy(placement = placement)),
            totalDistanceTraveled = state.totalDistanceTraveled + (if (reply.status == SpatialWalkStatus.Holding) reply.distanceMeters else 0))
        }
        retreatHandler.completed(reply)
        resumeSpatialWake()
      }
    case reply: org.interscity.htc.model.spatial.walking.SpatialHoldMoveReply =>
      state.civil.flatMap(_.pendingSiteMotion).filter { pending =>
        event.actorRefId == pending.domain.id &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(s"mobility.actor.${pending.domain.kind}") &&
          reply.generation == pending.generation && reply.motionId == pending.motionId &&
          reply.distanceMeters.isFinite && reply.distanceMeters >= 0 &&
          matchesAwaitedReply(siteMoveKey, siteMoveKind, reply.requestSeq)
      }.foreach { pending =>
        consumeAwaitedReply(siteMoveKey)
        val accepted = reply.status == org.interscity.htc.model.spatial.walking.SpatialWalkStatus.Holding
        for (held <- state.spatialActivityHold; placement <- reply.placement
             if placement.entity == held.placement.entity && placement.revision >= held.placement.revision) {
          state = state.copy(spatialActivityHold = Some(held.copy(placement = placement)),
            totalDistanceTraveled = state.totalDistanceTraveled + (if (accepted) reply.distanceMeters else 0.0))
        }
        val reached = accepted && state.spatialActivityHold.exists(_.placement.footprint.pose.position == pending.target)
        report(Map("tick" -> currentTick, "person_id" -> getEntityId, "motion_id" -> pending.motionId,
          "status" -> reply.status.toString, "distance_m" -> reply.distanceMeters, "reached" -> reached), "civil_site_move_result")
        onFinishSpontaneous(Some(civilHandler.siteMotionReceived(reached)))
      }
    case command: DetainCivilian =>
      val authorized = state.civil.exists(_.config.environment.exists(_.id == event.actorRefId)) &&
        StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment)
      val outcome = if (authorized) civilHandler.detain(command)
        else CivilArrestOutcome(reason = CivilArrestReason.Disabled)
      replyInteraction(event, CivilDetentionReply(command.arrestId, event.seq, outcome.accepted, outcome.reason,
        outcome.releaseTick, outcome.confrontationUntilTick), CivilEventType.CivilDetentionReply.toString)
    case reply: CivilNeighborhoodObserved =>
      val civil = state.civil.get
      if (civil.config.environment.exists(_.id == event.actorRefId) &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment) &&
          civil.pendingPerception.exists(p => p.requestId == reply.requestId && p.nodeId == reply.observation.nodeId &&
            p.tick == reply.observation.tick) && matchesAwaitedReply(perceptionKey, perceptionKind, reply.requestSeq)) {
        consumeAwaitedReply(perceptionKey)
        state = state.copy(civil = Some(civil.copy(pendingPerception = None)))
        val next = civilHandler.observationReceived(reply.observation)
        if (extensionWakeSuspended || next.nonEmpty)
          onFinishSpontaneous(if (extensionWakeSuspended) None else next)
        else continueObservedWake()
      }
    case _ => super.actInteractWith(event)
  } } finally refreshHarSignals()
  override protected def activityWakeTick(departureTick: Tick): Tick = {
    val native = civilHandler.activityWaiting(departureTick)
    if (state.civil.exists(_.config.harRuntime.nonEmpty)) math.min(native, harRuntime.activityWaiting(departureTick)) else native
  }
  override protected def retainPassiveAfterPlanFinished: Boolean = state.civil.exists(c =>
    c.config.harPerception.nonEmpty || c.config.harRuntime.nonEmpty)
  override protected def retainAfterPlanFinished(): Option[Tick] = {
    val next = civilHandler.planFinished()
    if (next.isEmpty && retainPassiveAfterPlanFinished) {
      state.spatialActivityHold.foreach { held =>
        sendMessageTo(held.domain.id, s"mobility.actor.${held.domain.kind}", CancelSpatialWalk(held.generation),
          SpatialWalkEventType.SpatialWalkCommand.toString)
      }
      val c = state.civil.get
      state = state.copy(spatialActivityHold = None, civil = Some(c.copy(harSignalPlanEnded = Some(currentTick))))
      refreshHarSignals()
    }
    next
  }
}
