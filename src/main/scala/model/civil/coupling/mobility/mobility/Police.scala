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
import org.interscity.htc.model.civil.support.PoliceHandler

class Police(properties: Properties) extends org.interscity.htc.model.mobility.actor.Person(properties) {
  override protected def internStateStrings(s: PersonState): PersonState = {
    val initialized = super.internStateStrings(s)
    initialized.copy(civilPolice = Some(initialized.civilPolice.getOrElse(PoliceState(PoliceConfig.fromConfig(org.interscity.htc.core.api.SimulatorSettingsRegistry.effective)))))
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
      state.pendingEntryDecision.isEmpty && state.disruptionRetryTick.isEmpty && police.pendingAction.isEmpty
    def requestArrest(request: RequestCivilArrest): Unit = {
      val env = police.config.environment.get
      requestInteraction(env.id, CivilActorClasses.Environment, request, CivilEventType.RequestCivilArrest.toString,
        actionKey, actionKind, env.actorType)
    }
    def publishPresence(stationary: Boolean): Unit = {
      if (police.config.enabled)
        for (env <- police.config.environment; node <- nodeId)
          sendMessageTo(env.id, CivilActorClasses.Environment, PolicePresenceChanged(node,
            stationary && tick >= police.config.actionStartTick && tick < police.config.actionEndTick),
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
  override protected def extensionWakeSuspended: Boolean = state.civilPolice.exists(_.pendingAction.nonEmpty)
  override protected def beforeMobilityWake(): Option[Tick] = {
    val next = policeHandler.beforeMobilityWake()
    if (!extensionWakeSuspended && policePort.canAct)
      policePort.publishPresence(stationary = next.nonEmpty)
    next
  }
  override protected def activityWakeTick(departureTick: Tick): Tick = policeHandler.activityWaiting(departureTick)
  override protected def retainAfterPlanFinished(): Option[Tick] = policeHandler.planFinished()

  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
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
