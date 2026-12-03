package org.interscity.htc
package model.mobility.support.car

import org.interscity.htc.model.disruption.*
import model.mobility.entity.state.CarState
import model.mobility.entity.state.enumeration.MovableStatusEnum
import scala.collection.mutable

final class CarEntryDecisionHandler(
  stateFn: () => CarState,
  tickFn: () => Long,
  vehicleIdFn: () => Long,
  ownerFn: () => Option[(Long, String, Long)],
  destinationFn: () => Long,
  requestFn: (Long, String, VehicleEntryDecisionRequest) => Unit,
  scheduleFn: Long => Unit,
  releaseRetainedFn: () => Unit,
  finishFn: (Long, String) => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  def offered(offer: LinkEntryOffer): Unit = {
    val s = stateFn()
    require(s.currentPath.exists(_._1 == offer.observation.linkId) && offer.token.actorId == vehicleIdFn(),
      "entry offer does not match the attempted link")
    s.pendingEntryOffer = Some(offer)
    s.entryOfferConsent = None
    s.entryReconsiderTick = None
    s.movableCurrentNode = offer.fromNode
    s.journey.reservedAdmissionLink = None
    s.disruptionObservations = s.disruptionObservations.filterNot(_.linkId == offer.observation.linkId) :+ offer.observation
    releaseRetainedFn()
    s.status = MovableStatusEnum.Waiting
    val route = s.currentPath.toList ++ s.bestRoute.toList.flatMap(_.toList)
    ownerFn() match {
      case Some((id, shard, tripSeq)) =>
        requestFn(id, shard, VehicleEntryDecisionRequest(vehicleIdFn(), tripSeq, offer, destinationFn(),
          route.map { case (link, node) => RoadHop(link, node) }))
      case None => decided(EntryDecision(EntryAction.Enter, EntryDecisionReason.ExplicitPolicy))
    }
  }

  def decided(decision: EntryDecision): Unit = {
    val s = stateFn()
    val offer = s.pendingEntryOffer.getOrElse(throw new IllegalStateException("entry decision without offer"))
    require(decision.action != EntryAction.Rejected, "Person rejected the active entry decision exchange")
    decision.action match {
      case EntryAction.ChangePlan =>
        s.movableCurrentPath = None
        s.pendingEntryOffer = None
        finishFn(offer.fromNode, "disruption_entry_plan_change")
      case EntryAction.Reroute if decision.route.isEmpty && offer.fromNode == destinationFn() =>
        s.pendingEntryOffer = None
        finishFn(offer.fromNode, "already_at_destination")
      case EntryAction.Reroute =>
        require(decision.route.nonEmpty && decision.route.last.nodeId == destinationFn() &&
          !decision.route.exists(_.linkId == offer.observation.linkId), "invalid entry detour")
        s.movableCurrentPath = None
        s.movablePendingJunctionPath = None
        s.movableBestRoute = Some(mutable.Queue.from(decision.route.map(h => (h.linkId, h.nodeId))))
        s.journey.sumoRerouteNo += 1
        s.pendingEntryOffer = None
        resume(offer.fromNode, tickFn() + 1L)
      case EntryAction.Enter =>
        s.entryOfferConsent = Some(offer.token)
        resume(offer.fromNode, tickFn() + 1L)
      case EntryAction.Wait =>
        s.disruptionWait = Some(DisruptionWait(ownerFn().map(_._1.toString).getOrElse("unowned"),
          vehicleIdFn(), "entry", tickFn(), Some(offer.observation.linkId)))
        val at = math.max(tickFn() + 1L, decision.reconsiderTick.getOrElse(tickFn() + 1L))
        s.entryReconsiderTick = Some(at)
        s.pendingEntryOffer = None
        resume(offer.fromNode, at)
      case EntryAction.Rejected => ()
    }
    reportFn(Map("vehicle_id" -> vehicleIdFn(), "link_id" -> offer.observation.linkId,
      "tick" -> tickFn(), "action" -> decision.action.toString, "reason" -> decision.reason.toString), "car_entry_decision")
  }

  private def resume(node: Long, at: Long): Unit = {
    val s = stateFn()
    s.journey.recoveryEntryNeedsAccess = true
    s.journey.recoveryEntryOrigin = Some(node)
    s.status = MovableStatusEnum.Ready
    scheduleFn(at)
  }

  private def closeWait(at: Long, truncated: Boolean): Unit = {
    val s = stateFn()
    s.disruptionWait.foreach(wait => DisruptionOutcomes.reportWait(wait, at, truncated, reportFn))
    s.disruptionWait = None
  }

  def finalizeWait(horizon: Long): Unit =
    stateFn().disruptionWait.foreach(wait => DisruptionOutcomes.reportWait(wait, horizon, true, reportFn))

  def deferEarlyWake(): Boolean = stateFn().entryReconsiderTick match {
    case Some(at) if tickFn() < at => scheduleFn(at); true
    case Some(_) =>
      closeWait(tickFn(), false)
      stateFn().entryReconsiderTick = None
      false
    case None => false
  }
}
