package org.interscity.htc.model.civil.actor

import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.{HarTeamHandler, HarTeamPolicy, HarTeamPerceptionHandler}

class PoliceTeam(properties: Properties) extends SimulationBaseActor[PoliceTeamState](properties) {
  private val replyKind = "HarRegistryReply"
  private def source(e: ActorInteractionEvent) = CivilEntityRef(e.actorRefId,
    StringUtil.getModelClassNameWithoutPackage(e.actorClassType), CreationTypeEnum.valueOf(e.actorType))
  private lazy val handler: HarTeamHandler = new HarTeamHandler(() => state, s => state = s,
    () => CivilEntityRef(getEntityId.toLong, CivilActorClasses.PoliceTeam, properties.actorType), () => currentTick,
    (message, key) => requestInteraction(state.registry.id, CivilActorClasses.Environment, message, message.getClass.getSimpleName,
      key, replyKind, state.registry.actorType),
    (target, message) => sendMessageTo(target.id, target.classType, message, message.getClass.getSimpleName, target.actorType),
    (id, child) => spawnDynamicActor(CivilActorClasses.ArrestTeam, id, child),
    tick => onFinishSpontaneous(tick),
    (data, label) => report(data + ("team_id" -> getEntityId), label), () => nativePerception.begin())
  private lazy val nativePerception: HarTeamPerceptionHandler = new HarTeamPerceptionHandler(() => state, s => state = s, () => currentTick,
    (target, query) => requestInteraction(target.id, target.classType, query, "HarObserveOfficer",
      HarPerceptionProtocol.officerKey(query.asOfTick, target), HarPerceptionProtocol.OfficerReplyKind, target.actorType),
    (target, reply) => sendMessageTo(target.id, target.classType, reply, "HarCaptureSampleReply", target.actorType),
    () => handler.onTick(), (data, label) => report(data + ("team_id" -> getEntityId), label))

  override protected def internStateStrings(s: PoliceTeamState): PoliceTeamState = s.copy(
    members = s.members.map(HarTeamInterning.member), observations = s.observations.map(HarTeamInterning.observation),
    pending = s.pending.map(p => p.copy(claim = p.claim.map(HarTeamInterning.claim))),
    missions = s.missions.map(m => m.copy(claim = HarTeamInterning.claim(m.claim), activeMembers = m.activeMembers.map(_.map(HarTeamInterning.ref)))),
    physicalSamples = s.physicalSamples.map(p => p.copy(officer = HarTeamInterning.ref(p.officer))),
    nativeRound = s.nativeRound.map(r => r.copy(received = r.received.map(org.interscity.htc.core.util.str.StringPool.intern))),
    deferredSamples = s.deferredSamples.map(r => r.copy(worker = HarTeamInterning.ref(r.worker))))
  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    handler.onTick()
    if (state.pending.nonEmpty || state.pendingBirth.nonEmpty || state.nativeRound.nonEmpty) deferFinishSpontaneous()
  }
  override protected def onDynamicActorInitialized(id: String, kind: String): Unit =
    if (StringUtil.getModelClassName(kind) == StringUtil.getModelClassName(CivilActorClasses.ArrestTeam)) handler.born(id.toLong)

  override protected def isKnownSupersededReply(event: ActorInteractionEvent): Boolean = event.data match {
    case r: HarRegistryReply => !isAwaitingReply(if (r.generation == 0) "har-register" else "har-claim", replyKind, r.requestSeq)
    case _ => super.isKnownSupersededReply(event)
  }
  override def actInteractWith(event: ActorInteractionEvent): Unit = event.data match {
    case r: HarRegistryReply =>
      val key = if (r.generation == 0) "har-register" else "har-claim"
      if (source(event).id == state.registry.id && source(event).classType == CivilActorClasses.Environment &&
          state.pending.exists(p => p.claim.fold(r.generation == 0)(_.generation == r.generation)) &&
          matchesAwaitedReply(key, replyKind, r.requestSeq)) {
        consumeAwaitedReply(key)
        if (r.generation == 0) handler.registered(r) else handler.claimed(r)
      }
    case reply: HarOfficerObservationReply =>
      val sender = HarTeamInterning.ref(source(event))
      state.nativeRound.filter(r => r.asOfTick == reply.asOfTick && !r.received.contains(sender.key) &&
        state.members.exists(_.officer.key == sender.key) && matchesAwaitedReply(
          HarPerceptionProtocol.officerKey(r.asOfTick, sender), HarPerceptionProtocol.OfficerReplyKind, reply.requestSeq)).foreach { r =>
        consumeAwaitedReply(HarPerceptionProtocol.officerKey(r.asOfTick, sender))
        nativePerception.observed(sender, reply)
      }
    case request: HarCaptureSampleRequest if nativePerception.requested(HarTeamInterning.ref(source(event)), request, event.seq) => ()
    case request: HarCaptureSampleRequest =>
      val mission = state.missions.find(m => m.claim.worker.key == source(event).key && m.claim.generation == request.generation)
      val reply = mission.filter(_ => !state.closing && request.asOfTick < currentTick)
        .map(m => HarTeamPolicy.sample(state, m.claim, request.asOfTick, event.seq))
        .getOrElse(HarCaptureSampleReply(event.seq, request.generation, request.asOfTick, HarSampleStatus.Invalid))
      replyInteraction(event, reply, "HarCaptureSampleReply")
    case HarOfficerObserved(observation) => handler.observed(source(event), observation)
    case HarOfficerMotionObserved(sample) => handler.physicalObserved(source(event), sample)
    case ready: HarCaptureReady => handler.ready(source(event), ready.generation)
    case changed: HarCaptureMembersChanged => handler.membersChanged(source(event), changed.generation, changed.members)
    case closed: HarCaptureClosed => handler.closed(source(event), closed.generation)
    case _ => ()
  }
}
