package org.interscity.htc.model.civil.actor

import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.HarCaptureHandler

class ArrestTeam(properties: Properties) extends SimulationBaseActor[ArrestTeamState](properties) {
  private val confirmKey = "har-confirm-capture"
  private val confirmKind = "HarCaptureReply"
  private val key = "har-capture-sample"
  private val replyKind = "HarCaptureSampleReply"
  private def fromTeam(event: ActorInteractionEvent): Boolean = event.actorRefId == state.claim.team.id &&
    StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(state.claim.team.classType)
  private lazy val handler = new HarCaptureHandler(() => state, s => state = s, () => currentTick,
    query => requestInteraction(state.claim.team.id, state.claim.team.classType, query, "HarCaptureSampleRequest", key,
      replyKind, state.claim.team.actorType),
    (target, message) => sendMessageTo(target.id, target.classType, message, message.getClass.getSimpleName, target.actorType),
    (tick, destruct) => onFinishSpontaneous(tick, destruct),
    (data, label) => report(data + ("worker_id" -> getEntityId), label),
    command => requestInteraction(state.claim.target.target.id, state.claim.target.target.classType, command,
      "HarConfirmCapture", confirmKey, confirmKind, state.claim.target.target.actorType))
  override protected def internStateStrings(s: ArrestTeamState): ArrestTeamState =
    s.copy(claim = HarTeamInterning.claim(s.claim), activeMembers = s.activeMembers.map(HarTeamInterning.ref))
  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    handler.onTick()
    if (state.pendingSample || state.pendingConfirmation) deferFinishSpontaneous()
  }
  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case r: HarCaptureReply => !isAwaitingReply(confirmKey, confirmKind, r.requestSeq)
    case r: HarCaptureSampleReply => !isAwaitingReply(key, replyKind, r.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }
  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
    case r: HarCaptureReply if state.pendingConfirmation && event.actorRefId == state.claim.target.target.id &&
        StringUtil.getModelClassName(event.actorClassType) == StringUtil.getModelClassName(state.claim.target.target.classType) &&
        r.generation == state.claim.generation && matchesAwaitedReply(confirmKey, confirmKind, r.requestSeq) =>
      consumeAwaitedReply(confirmKey); handler.confirmed(r)
    case r: HarCaptureSampleReply if fromTeam(event) && state.pendingSample && r.generation == state.claim.generation &&
        r.asOfTick == currentTick - 1 && matchesAwaitedReply(key, replyKind, r.requestSeq) =>
      consumeAwaitedReply(key); handler.sampled(r)
    case cancel: HarCancelCapture if fromTeam(event) && cancel.generation == state.claim.generation =>
      handler.close("cancelled-by-team")
    case _ => ()
  }
}
