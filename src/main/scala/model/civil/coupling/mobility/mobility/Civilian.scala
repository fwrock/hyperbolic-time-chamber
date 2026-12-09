package org.interscity.htc.model.civil.coupling.mobility.mobility

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.{ CivilPlanContinuation, PersonState, TripExecutionState }
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.civil.coupling.mobility.CivilMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilianHandler

class Civilian(properties: Properties) extends org.interscity.htc.model.mobility.actor.Person(properties) {
  override protected def internStateStrings(s: PersonState): PersonState = {
    val initialized = super.internStateStrings(s)
    val civil = initialized.civil.getOrElse(CivilState(CivilConfig.fromConfig(org.interscity.htc.core.api.SimulatorSettingsRegistry.effective)))
    civil.config.validatePlan(initialized.originalPlan.exists(_.isInstanceOf[PrivateVehicleLeg]))
    initialized.copy(civil = Some(civil.initialized(getEntityId.toLong)))
  }

  private def remaining(queue: RemainingQueue): List[PlanElement] =
    queue.dequeue.fold(List.empty[PlanElement]) { case (head, tail) => head :: remaining(tail) }

  private def walkTo(destination: Long): Option[List[PlanElement]] =
    state.currentPhysicalNodeId.flatMap { origin =>
      if (origin == destination) Some(Nil)
      else walkingHandler.prepareLeg(origin, destination, logWarn).map(leg => List(leg))
    }

  private val perceptionKey = "civil-neighborhood"
  private val perceptionKind = CivilEventType.CivilNeighborhoodObserved.toString

  private lazy val civilPort: CivilMobilityPort = new CivilMobilityPort {
    def civil: CivilState = state.civil.get
    def updateCivil(value: CivilState): Unit = state = state.copy(civil = Some(value))
    def tick: Long = currentTick
    def canChangeActivity: Boolean = state.tripExecution == TripExecutionState.Idle &&
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty &&
      civil.pendingPerception.isEmpty && civil.detention.isEmpty
    def nodeId: Option[Long] = state.currentPhysicalNodeId
    private def at(kind: String): Boolean = state.cursor.executed.lastOption.exists {
      case a: Activity => a.activityType == kind
      case _ => false
    }
    def atParticipation: Boolean = at("civil_participation")
    def atReturn: Boolean = at("civil_return")

    def depart(destination: Long, duration: Long): Boolean = {
      val current = state.cursor.executed.lastOption.collect { case a: Activity => a }
      (current, walkTo(destination)) match {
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
              Activity("civil_participation", destination, Duration(duration)))))
          true
        case _ => false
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
      state.pendingRoutingDecision.isEmpty && state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty
    override def cancelCivilPerception(): Unit = consumeAwaitedReply(perceptionKey)
    override def scheduleCivilWake(tick: Long): Unit = scheduleEvent(tick)
    override def notifyCustodyReleased(arrestId: String): Unit =
      civil.config.environment.foreach(env => sendMessageTo(env.id, CivilActorClasses.Environment,
        CivilCustodyReleased(arrestId), CivilEventType.CivilCustodyReleased.toString, env.actorType))

    override def requestObservation(): Unit = {
      val env = civil.config.environment.get
      val request = Math.addExact(civil.perceptionRequestId, 1L)
      val node = nodeId.get
      updateCivil(civil.copy(perceptionRequestId = request,
        pendingPerception = Some(CivilPendingPerception(request, node, tick))))
      requestInteraction(env.id, CivilActorClasses.Environment, ObserveCivilNeighborhood(request, node),
        CivilEventType.ObserveCivilNeighborhood.toString, perceptionKey, perceptionKind, env.actorType)
    }

    override def publishPresence(stationary: Boolean): Unit = {
      if (civil.config.enabled && civil.config.environment.nonEmpty)
        for (env <- civil.config.environment; node <- nodeId)
          sendMessageTo(env.id, CivilActorClasses.Environment,
            CivilPresenceChanged(node, civil.status, stationary, civil.phase),
            CivilEventType.CivilPresenceChanged.toString, env.actorType)
    }

    def report(data: Map[String, Any], label: String): Unit =
      Civilian.this.report(data + ("person_id" -> getEntityId), label)
  }
  private lazy val civilHandler = new CivilianHandler(civilPort)

  override protected def extensionWakeSuspended: Boolean = state.civil.exists(_.pendingPerception.nonEmpty)

  override protected def beforeMobilityWake(): Option[Tick] = {
    val next = civilHandler.beforeMobilityWake()
    if (next.isEmpty && !extensionWakeSuspended && civilPort.canChangeActivity)
      civilPort.publishPresence(stationary = false)
    next
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
    case command: DetainCivilian =>
      val authorized = state.civil.exists(_.config.environment.exists(_.id == event.actorRefId)) &&
        StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment)
      val outcome = if (authorized) civilHandler.detain(command)
        else CivilArrestOutcome(reason = CivilArrestReason.Disabled)
      replyInteraction(event, CivilDetentionReply(command.arrestId, event.seq, outcome.accepted, outcome.reason,
        outcome.releaseTick), CivilEventType.CivilDetentionReply.toString)
    case reply: CivilNeighborhoodObserved =>
      val civil = state.civil.get
      if (civil.config.environment.exists(_.id == event.actorRefId) &&
          StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(CivilActorClasses.Environment) &&
          civil.pendingPerception.exists(p => p.requestId == reply.requestId && p.nodeId == reply.observation.nodeId &&
            p.tick == reply.observation.tick) && matchesAwaitedReply(perceptionKey, perceptionKind, reply.requestSeq)) {
        consumeAwaitedReply(perceptionKey)
        state = state.copy(civil = Some(civil.copy(pendingPerception = None)))
        onFinishSpontaneous(Some(civilHandler.observationReceived(reply.observation)))
      }
    case _ => super.actInteractWith(event)
  }
  override protected def activityWakeTick(departureTick: Tick): Tick = civilHandler.activityWaiting(departureTick)
  override protected def retainAfterPlanFinished(): Option[Tick] = civilHandler.planFinished()
}
