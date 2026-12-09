package org.interscity.htc
package model.mobility.support.person

import core.entity.event.ActorInteractionEvent
import org.interscity.htc.model.disruption.*
import model.mobility.entity.state.{PersonState, TripExecutionState}
import model.mobility.entity.state.plan.{Activity, PrivateVehicleLeg}
import org.interscity.htc.core.util.str.StringPool

final class PersonEntryDecisionHandler(
  stateFn: () => PersonState,
  setStateFn: PersonState => Unit,
  tickFn: () => Long,
  matchesTripFn: (Long, Long) => Boolean,
  workerFn: () => Option[Long],
  queryFn: (Long, EntryRouteRequest) => Unit,
  estimateFn: EntryRouteRequest => EntryRouteOptions,
  replyFn: (Long, String, Long, EntryDecision) => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  def requested(event: ActorInteractionEvent, data: VehicleEntryDecisionRequest): Boolean = {
    val s = stateFn()
    val activeVehicle = s.cursor.executed.lastOption.collect { case p: PrivateVehicleLeg => p.vehicle.id }
    val expectedDestination = s.cursor.remaining.dropCurrentLegRun._2.dequeue.collect { case (a: Activity, _) => a.nodeId }
    val valid = expectedDestination.contains(data.destinationNode) && activeVehicle.contains(event.actorRefId) && data.vehicleId == event.actorRefId &&
      data.offer.token.actorId == event.actorRefId && matchesTripFn(data.vehicleId, data.tripRequestSeq) &&
      s.tripExecution.isInstanceOf[TripExecutionState.Traveling]
    if (!valid) {
      replyFn(event.actorRefId, event.shardRefId, event.seq, EntryDecision(EntryAction.Rejected, EntryDecisionReason.InvalidRequest))
      return false
    }
    val tick = tickFn()
    val knowledge = (s.disruptionKnowledge.filterNot(_.linkId == data.offer.observation.linkId) :+ data.offer.observation)
      .filter(o => tick < o.clearanceTick.getOrElse(o.observedTick + s.disruptionPolicy.reconsiderAfterTicks))
    val request = EntryRouteRequest(data.offer, data.destinationNode, data.remainingRoute, knowledge,
      s.modeChoiceWeights.avgCarSpeedMs, core.util.SimulationClock.current.secondsPerTick)
    val worker = workerFn()
    val pending = PendingEntryDecision(data.vehicleId, StringPool.intern(event.shardRefId), event.seq, request, worker)
    val traveling = s.tripExecution.asInstanceOf[TripExecutionState.Traveling]
    setStateFn(s.copy(disruptionKnowledge = knowledge, pendingEntryDecision = Some(pending),
      tripExecution = traveling.copy(physicalNodeId = data.offer.fromNode)))
    worker match {
      case Some(id) => queryFn(id, request)
      case None => completed(estimateFn(request))
    }
    true
  }

  def completed(options: EntryRouteOptions): Unit = {
    val s = stateFn()
    s.pendingEntryDecision.foreach { pending =>
      val (decision, memory) = EntryDecisionRule.choose(s.disruptionPolicy, pending.request, options, tickFn(), s.entryDecisionMemory)
      setStateFn(s.copy(pendingEntryDecision = None, entryDecisionMemory = memory))
      replyFn(pending.vehicleId, pending.vehicleShard, pending.requestSeq, decision)
      reportFn(Map("vehicle_id" -> pending.vehicleId, "link_id" -> pending.request.offer.observation.linkId,
        "tick" -> tickFn(), "action" -> decision.action.toString, "reason" -> decision.reason.toString,
        "current_travel_ticks" -> options.current.map(_.travelTicks).getOrElse(-1.0),
        "detour_travel_ticks" -> options.detour.map(_.travelTicks).getOrElse(-1.0)), "person_entry_decision")
    }
  }
}
