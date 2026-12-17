package org.interscity.htc.model.civil.support

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*

object CivilArrestCoordinator {
  def key(id: String): String = s"civil-detention:$id"
  val ReplyKind = CivilEventType.CivilDetentionReply.toString

  def select(s: CivilEnvironmentState, request: RequestCivilArrest, now: Long): Option[(CivilEntityRef, Long)] = {
    val visible = if (request.vision == PoliceVision.CoLocated || request.requireSameNode) Set(request.nodeId)
      else s.neighborhoods.get(request.nodeId.toString).fold(Set.empty[Long])(_.nodes.toSet) + request.nodeId
    val reserved = s.pendingArrests.valuesIterator.map(_.target.key).toSet ++ s.custody.keySet
    val spatial = request.visibleEntities.map(_.map(_.key).toSet)
    val candidates = s.members.iterator.filterNot(p => reserved(p._1)).flatMap { case (member, history) =>
      for {
        presence <- history.find(_.tick < now)
        if presence.stationary && presence.status == CivilStatus.Active &&
          (!request.lemosCapture || presence.behavior == CivilBehaviorKind.Lemos2015) &&
          spatial.fold(visible(presence.nodeId))(_(member)) &&
          (!(request.requireSameNode || request.vision == PoliceVision.CoLocated) || presence.nodeId == request.nodeId)
        target <- s.memberRefs.get(member)
      } yield (target, presence.nodeId)
    }.toVector.sortBy(p => (p._1.id, p._1.classType))
    if (candidates.isEmpty) None else request.selection match {
      case PoliceTargetSelection.LowestId => Some(candidates.head)
      case PoliceTargetSelection.Uniform => Some(candidates((CivilRandom.unit(request.selectionSeed) * candidates.size).toInt))
    }
  }
}

final class CivilArrestCoordinator(
  stateFn: () => CivilEnvironmentState,
  setStateFn: CivilEnvironmentState => Unit,
  tickFn: () => Long,
  environmentIdFn: () => Long,
  sendFn: (CivilEntityRef, AnyRef, String) => Unit,
  detainFn: (CivilEntityRef, DetainCivilian) => Unit,
  matchesFn: (String, String, Long) => Boolean,
  consumeFn: String => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  private def ref(event: ActorInteractionEvent) = CivilEntityRef(event.actorRefId,
    StringUtil.getModelClassNameWithoutPackage(event.actorClassType), CreationTypeEnum.valueOf(event.actorType))
  private def answer(route: CivilPoliceReplyRoute, outcome: CivilArrestOutcome): Unit =
    sendFn(route.police, CivilArrestResult(route.requestId, route.requestSeq, outcome), CivilEventType.CivilArrestResult.toString)

  def requested(event: ActorInteractionEvent, request: RequestCivilArrest): Unit = {
    val s = stateFn()
    val police = ref(event)
    val route = CivilPoliceReplyRoute(police, request.requestId, event.seq)
    def rejected(reason: CivilArrestReason): Unit = answer(route, CivilArrestOutcome(reason = reason))
    if (!s.arrestsEnabled || !s.policeMembers.get(police.key).flatMap(_.headOption)
        .exists(p => p.stationary && p.nodeId == request.nodeId)) {
      rejected(CivilArrestReason.Disabled)
      return
    }
    s.policeOperations.get(police.key) match {
      case Some(op) if request.requestId == op.requestId =>
        op.outcome match {
          case Some(outcome) => answer(route, outcome)
          case None =>
            val id = op.pendingArrestId.get
            val pending = s.pendingArrests(id)
            setStateFn(s.copy(pendingArrests = s.pendingArrests.updated(id,
              pending.copy(replies = (pending.replies :+ route).distinct))))
        }
        return
      case Some(op) if request.requestId < op.requestId || op.pendingArrestId.nonEmpty =>
        rejected(CivilArrestReason.StaleRequest)
        return
      case Some(op) if op.busyUntilTick.exists(_ > tickFn()) =>
        rejected(CivilArrestReason.PoliceBusy)
        return
      case _ => ()
    }
    CivilArrestCoordinator.select(s, request, tickFn()) match {
      case None =>
        val outcome = CivilArrestOutcome(reason = CivilArrestReason.NoTarget)
        setStateFn(s.copy(policeOperations = s.policeOperations.updated(police.key,
          CivilPoliceOperation(request.requestId, outcome = Some(outcome)))))
        answer(route, outcome)
      case Some((target, node)) =>
        val sequence = Math.addExact(s.arrestSequence, 1L)
        val id = s"civil-arrest:${environmentIdFn()}:$sequence"
        val pending = CivilPendingArrest(id, target, node, request.durationTicks, tickFn(), List(route), request.confrontationTicks)
        setStateFn(s.copy(arrestSequence = sequence, pendingArrests = s.pendingArrests.updated(id, pending),
          policeOperations = s.policeOperations.updated(police.key, CivilPoliceOperation(request.requestId, Some(id)))))
        detainFn(target, DetainCivilian(id, node, request.durationTicks, request.confrontationTicks))
    }
  }

  def completed(event: ActorInteractionEvent, reply: CivilDetentionReply): Unit = {
    val s = stateFn()
    s.pendingArrests.get(reply.arrestId).foreach { pending =>
      if (pending.target.key == ref(event).key && matchesFn(CivilArrestCoordinator.key(reply.arrestId),
          CivilArrestCoordinator.ReplyKind, reply.requestSeq)) {
        consumeFn(CivilArrestCoordinator.key(reply.arrestId))
        val accepted = reply.accepted && reply.releaseTick.nonEmpty
        val outcome = CivilArrestOutcome(Some(reply.arrestId), Some(pending.target), accepted,
          if (accepted) CivilArrestReason.Accepted else reply.reason, reply.releaseTick,
          if (accepted) reply.confrontationUntilTick else None)
        val custody = if (accepted && reply.releaseTick.exists(_ > tickFn()))
          s.custody.updated(pending.target.key, CivilCustody(reply.arrestId, pending.target,
            reply.releaseTick.get - pending.durationTicks, reply.releaseTick.get)) else s.custody
        var operations = s.policeOperations
        pending.replies.foreach { route => operations = operations.updated(route.police.key,
          CivilPoliceOperation(route.requestId, outcome = Some(outcome), busyUntilTick = outcome.confrontationUntilTick)) }
        setStateFn(s.copy(pendingArrests = s.pendingArrests - reply.arrestId, custody = custody, policeOperations = operations))
        pending.replies.foreach(answer(_, outcome))
        reportFn(Map("tick" -> tickFn(), "arrest_id" -> reply.arrestId, "target_id" -> pending.target.id,
          "accepted" -> accepted, "reason" -> outcome.reason.toString,
          "release_tick" -> reply.releaseTick.getOrElse(-1L)), "civil_arrest_outcome")
      }
    }
  }

  def released(event: ActorInteractionEvent, release: CivilCustodyReleased): Unit = {
    val s = stateFn()
    val member = ref(event).key
    if (s.custody.get(member).exists(_.arrestId == release.arrestId))
      setStateFn(s.copy(custody = s.custody - member))
  }
}
