package org.interscity.htc.model.civil.actor

import org.interscity.htc.model.civil.support.CivilEnvironmentChanges
import org.interscity.htc.model.civil.support.CivilProtestCoupling
import org.interscity.htc.model.rail.entity.event.enumeration.RailEventType

import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ ActorInteractionEvent, SpontaneousEvent }
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.str.{StringPool, StringUtil}
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{ CivilNeighborhood, CivilArrestCoordinator, CivilRoadCoupling }
import org.interscity.htc.model.disruption.*

class CivilEnvironment(properties: Properties) extends SimulationBaseActor[CivilEnvironmentState](properties) {
  override protected def entityChangeHandler =
    org.interscity.htc.core.change.ChangeRuntime(context.system).currentOption.flatMap(_.modelForNamespace("civil")).map { id =>
      new CivilEnvironmentChanges(id)
    }

  private lazy val roadCoupling = new CivilRoadCoupling(() => state, s => state = s, () => currentTick,
    (target, update) => requestInteraction(target.linkId, ModelBindings.active.roadLinkActorClassType, update,
      DynamicRoadEventType.OwnedDisruptionUpdate.toString, CivilRoadCoupling.key(update.channelId, target.linkId),
      DynamicRoadEventType.OwnedDisruptionAck.toString, target.actorType), (data, label) => report(data, label))

  private lazy val protestCoupling = new CivilProtestCoupling(
    () => state, s => state = s,
    (linkId, data) => sendMessageTo(linkId, ModelBindings.active.roadLinkActorClassType, data,
      RailEventType.SetLinkProtestCount.toString))

  private def refreshRoadWake(): Unit = {
    if (state.roadCoupling.exists(_.enabled)) {
      val desired = (roadCoupling.nextWake() ++ state.protestNextTick.filter(_ >= currentTick)).minOption
      nextSelfTick.filter(_ >= currentTick) match {
        case Some(existing) => desired.filter(_ < existing).foreach(scheduleEvent(_))
        case None => onFinishSpontaneous(desired)
      }
    }
  }
  private lazy val arrestCoordinator = new CivilArrestCoordinator(
    () => state, s => state = s, () => currentTick, () => getEntityId.toLong,
    (target, data, kind) => sendMessageTo(target.id, target.classType, data, kind, target.actorType),
    (target, command) => requestInteraction(target.id, target.classType, command,
      CivilEventType.DetainCivilian.toString, CivilArrestCoordinator.key(command.arrestId),
      CivilArrestCoordinator.ReplyKind, target.actorType),
    (key, kind, seq) => matchesAwaitedReply(key, kind, seq), key => consumeAwaitedReply(key),
    (data, label) => report(data, label))

  override protected def internStateStrings(s: CivilEnvironmentState): CivilEnvironmentState = {
    val config = s.roadCoupling.getOrElse(CivilRoadConfig.fromConfig(org.interscity.htc.core.api.SimulatorSettingsRegistry.effective))
    s.copy(neighborhoods = s.neighborhoods.map { case (id, nodes) => StringPool.intern(id) -> nodes },
      roadCoupling = Some(config), scheduleOnTimeManager = s.scheduleOnTimeManager || config.enabled || s.protestCoupling.nonEmpty,
      startTick = (Option.when(config.enabled)(math.max(s.startTick, config.beginTick)) ++
        s.protestCoupling.map(c => math.max(s.startTick, c.beginTick))).minOption.getOrElse(s.startTick))
  }

  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    val road = if (state.roadCoupling.exists(_.enabled)) roadCoupling.onTick() else None
    val protest = protestCoupling.onTick(currentTick)
    onFinishSpontaneous((road ++ protest).minOption)
  }

  override def actInteractWith(event: ActorInteractionEvent): Unit = {
    val source = CivilEntityRef(event.actorRefId, StringPool.intern(StringUtil.getModelClassNameWithoutPackage(event.actorClassType)),
      CreationTypeEnum.valueOf(event.actorType))
    val member = source.key
    event.data match {
      case authorize: HarAuthorizeCapture =>
        val (updated, status) = org.interscity.htc.model.civil.support.HarTeamRegistry.authorize(state, source, authorize.claim)
        state = updated
        replyInteraction(event, HarCaptureRegistryReply(event.seq, authorize.claim.generation, false, status), "HarCaptureRegistryReply")
      case commit: HarCommitCapture =>
        val (updated, status) = org.interscity.htc.model.civil.support.HarTeamRegistry.commit(state, source, commit.claim)
        state = updated
        replyInteraction(event, HarCaptureRegistryReply(event.seq, commit.claim.generation, true, status), "HarCaptureRegistryReply")
      case abort: HarAbortCapture =>
        state = org.interscity.htc.model.civil.support.HarTeamRegistry.abort(state, source, abort.claim)
        replyInteraction(event, HarCaptureRegistryReply(event.seq, abort.claim.generation, false,
          if (source.key == HarTeamInterning.ref(abort.claim.target.target).key) HarRegistryStatus.Granted else HarRegistryStatus.Invalid), "HarCaptureRegistryReply")
      case register: HarRegisterTeam =>
        val (updated, status) = org.interscity.htc.model.civil.support.HarTeamRegistry.register(state, source, register.members)
        state = updated
        replyInteraction(event, HarRegistryReply(event.seq, 0, status), "HarRegistryReply")
      case request: HarClaimTarget =>
        val (updated, status) = org.interscity.htc.model.civil.support.HarTeamRegistry.claim(state, source, request.claim)
        state = updated
        report(Map("tick" -> currentTick, "team_id" -> source.id, "target_id" -> request.claim.target.target.id,
          "generation" -> request.claim.generation, "status" -> status.toString), "har_target_claimed")
        replyInteraction(event, HarRegistryReply(event.seq, request.claim.generation, status), "HarRegistryReply")
      case release: HarReleaseTarget =>
        val updated = org.interscity.htc.model.civil.support.HarTeamRegistry.release(state, source, release.claim)
        if (updated != state) report(Map("tick" -> currentTick, "target_id" -> release.claim.target.target.id,
          "generation" -> release.claim.generation), "har_target_released")
        state = updated
      case request: ObserveCivilNeighborhood =>
        val base = CivilNeighborhood.observe(state, member, request.nodeId, currentTick, request.visibleEntities)
        val observation = if (request.includeLemos) {
          val global = org.interscity.htc.model.civil.support.LemosPopulation.snapshot(state, currentTick)
          state = state.copy(lemosGlobalSnapshot = Some(global))
          base.copy(lemos = Some(org.interscity.htc.model.civil.support.LemosPopulation.observe(
            state, member, request.nodeId, currentTick, request.visibleEntities, global)))
        } else base
        replyInteraction(event, CivilNeighborhoodObserved(request.requestId, event.seq, observation),
          CivilEventType.CivilNeighborhoodObserved.toString)
      case update: CivilPresenceChanged =>
        state = CivilNeighborhood.updated(state, member,
          CivilPresence(currentTick, update.nodeId, update.status, update.stationary, update.phase, update.behavior))
        state = state.copy(memberRefs = state.memberRefs.updated(member, source))
      case update: PolicePresenceChanged =>
        val updated = CivilNeighborhood.updated(state.copy(members = state.policeMembers), member,
          CivilPresence(currentTick, update.nodeId, status = if (update.available) CivilStatus.Inactive else CivilStatus.Fighting, stationary = update.stationary))
        state = state.copy(policeMembers = updated.members, memberRefs = state.memberRefs.updated(member, source))
      case request: RequestCivilArrest => arrestCoordinator.requested(event, request)
      case reply: CivilDetentionReply =>
        arrestCoordinator.completed(event, reply)
        refreshRoadWake()
      case released: CivilCustodyReleased => arrestCoordinator.released(event, released)
      case ack: OwnedDisruptionAck =>
        val key = CivilRoadCoupling.key(ack.channelId, event.actorRefId)
        state.roadPending.get(key).foreach { pending =>
          if (pending.update.revision == ack.revision && StringUtil.getModelClassName(event.actorClassType) ==
              StringUtil.getModelClassName(ModelBindings.active.roadLinkActorClassType) &&
              matchesAwaitedReply(key, DynamicRoadEventType.OwnedDisruptionAck.toString, ack.requestSeq)) {
            consumeAwaitedReply(key)
            roadCoupling.acknowledged(key, ack)
            refreshRoadWake()
          }
        }
      case _ => ()
    }
  }
}
