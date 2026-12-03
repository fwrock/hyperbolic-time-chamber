package org.interscity.htc.model.disruption

import org.interscity.htc.core.entity.event.data.BaseEventData

final case class EntryOfferToken(actorId: Long, linkId: Long, activeIds: List[String],
  movementFactor: Double, maximumTravelTicks: Long, microSnapshot: Boolean = false) {
  def matches(actor: Long, observation: DisruptionObservation, travelTicks: Long): Boolean =
    actorId == actor && linkId == observation.linkId && observation.entryAllowed &&
      activeIds == observation.activeIds && (microSnapshot || movementFactor == observation.movementFactor) &&
      travelTicks <= maximumTravelTicks

  def covers(observation: DisruptionObservation): Boolean =
    linkId == observation.linkId && (if (microSnapshot) observation.activeIds.forall(activeIds.contains)
      else activeIds == observation.activeIds && movementFactor == observation.movementFactor)
}

final case class LinkEntryOffer(requestSeq: Long, fromNode: Long, toNode: Long,
  observation: DisruptionObservation, nominalTravelTicks: Long, estimatedTravelTicks: Long, token: EntryOfferToken)
  extends BaseEventData

final case class RoadHop(linkId: Long, nodeId: Long)
final case class EntryRouteEstimate(path: List[RoadHop], travelTicks: Double)
final case class EntryRouteOptions(current: Option[EntryRouteEstimate], detour: Option[EntryRouteEstimate], nominalCurrentTicks: Option[Double])
final case class EntryRouteRequest(offer: LinkEntryOffer, destinationNode: Long, remainingRoute: List[RoadHop],
  knownConditions: List[DisruptionObservation], assumedSpeedMps: Double, secondsPerTick: Double) {
  require(assumedSpeedMps.isFinite && assumedSpeedMps > 0 && secondsPerTick.isFinite && secondsPerTick > 0,
    "invalid entry routing speed or clock")
}

final case class VehicleEntryDecisionRequest(vehicleId: Long, tripRequestSeq: Long, offer: LinkEntryOffer,
  destinationNode: Long, remainingRoute: List[RoadHop]) extends BaseEventData
final case class EntryRoutesQuery(request: EntryRouteRequest) extends BaseEventData
final case class EntryRoutesReply(requestSeq: Long, options: EntryRouteOptions) extends BaseEventData

enum EntryAction:
  case Enter, Wait, Reroute, ChangePlan, Rejected

enum EntryDecisionReason:
  case AcceptableDelay, BetterDetour, AnnouncedClearance, UnknownClearance, WaitBudgetExhausted,
    NoAlternative, NoFeasibleRoute, ExplicitPolicy, InvalidRequest

final case class EntryDecision(action: EntryAction, reason: EntryDecisionReason,
  reconsiderTick: Option[Long] = None, route: List[RoadHop] = Nil)
final case class VehicleEntryDecisionReply(requestSeq: Long, decision: EntryDecision) extends BaseEventData

final case class EntryPlanChangeKey(linkId: Long, activeIds: List[String])
final case class EntryDecisionMemory(waitLinkId: Option[Long] = None, waitSinceTick: Option[Long] = None,
  lastRerouteTick: Option[Long] = None, appliedPlanChanges: List[EntryPlanChangeKey] = Nil)

final case class PendingEntryDecision(vehicleId: Long, vehicleShard: String, requestSeq: Long,
  request: EntryRouteRequest, workerId: Option[Long] = None)

object EntryDecisionRule {
  def choose(policy: DisruptionPolicy, request: EntryRouteRequest, options: EntryRouteOptions,
    now: Long, memory: EntryDecisionMemory): (EntryDecision, EntryDecisionMemory) = {
    val link = request.offer.observation.linkId
    val planChangeKey = EntryPlanChangeKey(link, request.offer.observation.activeIds.sorted)
    // The replacement journey can encounter the same offer before moving; applying
    // skip/return again would repeatedly edit the plan at the same physical node.
    val response = if (memory.appliedPlanChanges.contains(planChangeKey) &&
      (policy.response == JourneyResponse.ReturnToOrigin || policy.response == JourneyResponse.SkipActivity))
      JourneyResponse.Reroute else policy.response
    val since = if (memory.waitLinkId.contains(link)) memory.waitSinceTick.getOrElse(now) else now
    val waited = math.max(0L, now - since)
    val remainingWait = math.max(0L, policy.maximumWaitTicks - waited)
    def enter(reason: EntryDecisionReason) = EntryDecision(EntryAction.Enter, reason)
    def waitUntil(at: Long, reason: EntryDecisionReason) =
      EntryDecision(EntryAction.Wait, reason, Some(math.max(now + 1L, at)))
    val current = options.current.map(_.travelTicks)
    val canReroute = memory.lastRerouteTick.forall(t => now - t >= policy.rerouteCooldownTicks)
    val detour = options.detour.filter(r => r.travelTicks.isFinite && r.travelTicks >= 0)
    val decision = response match {
      case JourneyResponse.ReturnToOrigin | JourneyResponse.SkipActivity =>
        EntryDecision(EntryAction.ChangePlan, EntryDecisionReason.ExplicitPolicy)
      case _ if current.isEmpty =>
        detour.filter(_ => canReroute).map(r => EntryDecision(EntryAction.Reroute, EntryDecisionReason.BetterDetour, route = r.path))
          .getOrElse(waitUntil(now + policy.reconsiderAfterTicks, EntryDecisionReason.NoFeasibleRoute))
      case JourneyResponse.Continue => enter(EntryDecisionReason.ExplicitPolicy)
      case JourneyResponse.Wait if remainingWait > 0 =>
        waitUntil(now + math.min(remainingWait, policy.reconsiderAfterTicks), EntryDecisionReason.ExplicitPolicy)
      case JourneyResponse.Wait => enter(EntryDecisionReason.WaitBudgetExhausted)
      case _ =>
        val eta = current.get
        val delay = math.max(0.0, eta - options.nominalCurrentTicks.getOrElse(eta))
        if (delay <= policy.acceptableDelayTicks) enter(EntryDecisionReason.AcceptableDelay)
        else {
          val alternative = detour.filter(r => canReroute && r.travelTicks < eta && eta - r.travelTicks >= policy.minimumRerouteBenefitTicks)
          val clearance = request.offer.observation.clearanceTick.filter(t => t > now && t - now <= remainingWait)
          val waiting = for (at <- clearance; nominal <- options.nominalCurrentTicks if at - now + nominal < eta) yield (at, at - now + nominal)
          (alternative, waiting) match {
            case (Some(route), Some((at, total))) if total < route.travelTicks => waitUntil(at, EntryDecisionReason.AnnouncedClearance)
            case (Some(route), _) => EntryDecision(EntryAction.Reroute, EntryDecisionReason.BetterDetour, route = route.path)
            case (_, Some((at, _))) => waitUntil(at, EntryDecisionReason.AnnouncedClearance)
            case _ if request.offer.observation.clearanceTick.isEmpty && remainingWait > 0 =>
              waitUntil(now + math.min(remainingWait, policy.reconsiderAfterTicks), EntryDecisionReason.UnknownClearance)
            case _ if remainingWait == 0 => enter(EntryDecisionReason.WaitBudgetExhausted)
            case _ => enter(EntryDecisionReason.NoAlternative)
          }
        }
    }
    val updated = decision.action match {
      case EntryAction.Wait => memory.copy(waitLinkId = Some(link), waitSinceTick = Some(since))
      case EntryAction.Reroute => memory.copy(waitLinkId = None, waitSinceTick = None, lastRerouteTick = Some(now))
      case EntryAction.ChangePlan => memory.copy(waitLinkId = None, waitSinceTick = None,
        appliedPlanChanges = memory.appliedPlanChanges :+ planChangeKey)
      case _ => memory.copy(waitLinkId = None, waitSinceTick = None)
    }
    (decision, updated)
  }
}
