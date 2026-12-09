package org.interscity.htc
package model.mobility.support.link

import core.entity.event.ActorInteractionEvent

import org.interscity.htc.model.disruption.*
import model.mobility.entity.state.LinkState
import model.mobility.entity.event.data.EnterLinkData
import model.mobility.entity.state.enumeration.{ActorTypeEnum, EventTypeEnum}

import org.interscity.htc.core.util.str.StringPool

class LinkDisruptionHandler(
  stateFn: () => LinkState,
  tickFn: () => Long,
  linkIdFn: () => Long,
  sendFn: (Long, String, AnyRef, String) => Unit,
  scheduleFn: Long => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  private def observation: DisruptionObservation = {
    val s = stateFn(); val tick = tickFn()
    val c = if (s.isMicroMode) {
      val view = new MicroDisruptionView(s.disruptions, s.lanes, s.length, tick.toDouble)
      RoadConditions(view.entryAllowed(0, s.length), view.entryFactor(0, s.length), view.active.map(_.id).sorted)
    } else RoadDisruption.conditions(s.disruptions, s.lanes, tick)
    val active = s.disruptions.filter(_.active(tick))
    val clearance = Option.when(active.nonEmpty && active.forall(_.announceClearance))(active.map(_.endTick).max)
    DisruptionObservation(linkIdFn(), tick, c.entryAllowed, c.movementFactor, c.activeIds, clearance)
  }

  def validate(): Unit = {
    val s = stateFn()
    RoadDisruption.validate(s.disruptions, s.lanes)
    require((s.disruptions.isEmpty && !s.dynamicDisruptionConfig.enabled) || s.mesoCapacity.isEmpty, "disruptions do not support separate MESO capacity")
    require(s.disruptions.forall(e => e.fromPositionMeters < s.length && e.toPositionMeters.forall(_ <= s.length)),
      "disruption spatial interval outside link")
    if ((s.disruptions.nonEmpty || s.dynamicDisruptionConfig.enabled) && s.isMicroMode) {
      require(s.microEntry.enabled, "MICRO disruptions require physical queued admission")
      require(!model.mobility.util.VehicleSimulationConfig.microDelegatedScheduling, "MICRO disruptions do not yet support delegated MICRO scheduling")
    } else require(s.disruptions.forall(e => e.fromPositionMeters == 0 && e.toPositionMeters.isEmpty && e.affectedLanes.isEmpty),
      "spatial and lane-speed disruptions require MICRO")
  }

  def updateOwned(event: ActorInteractionEvent, update: OwnedDisruptionUpdate): OwnedDisruptionAck = {
    val s = stateFn()
    val source = DynamicDisruptionSource(event.actorRefId, event.actorClassType)
    val mutation = OwnedRoadDisruption(s.dynamicDisruptionConfig, s.dynamicDisruptionLedger, s.disruptions,
      source, update, tickFn(), s.lanes, s.length, s.isMicroMode)
    if (mutation.accepted && mutation.reason == OwnedDisruptionReason.Applied) {
      s.disruptions = mutation.events
      s.dynamicDisruptionLedger = mutation.ledger
      registerNextBoundary()
      reportFn(Map("tick" -> tickFn(), "link_id" -> linkIdFn(), "source_id" -> event.actorRefId,
        "channel_id" -> update.channelId, "revision" -> update.revision,
        "active" -> update.restriction.nonEmpty, "effective_tick" -> update.effectiveTick,
        "valid_until_tick" -> update.validUntilTick.getOrElse(-1L)), "link_owned_disruption_updated")
    }
    OwnedDisruptionAck(update.channelId, update.revision, event.seq, mutation.accepted,
      mutation.reason, mutation.appliedRevision)
  }

  def beforeEntry(event: ActorInteractionEvent, data: EnterLinkData): Boolean = {
    val s = stateFn()
    if (s.disruptions.isEmpty && !s.dynamicDisruptionConfig.enabled) return true
    require(data.actorType == ActorTypeEnum.Car && !data.mesoOriginAtEnd,
      "disrupted links currently support full-link Car traversals only")
    if (s.disruptions.isEmpty) return true
    if (s.registered.containsActor(event.actorRefId)) return true
    val microView = new MicroDisruptionView(s.disruptions, s.lanes, s.length, tickFn().toDouble)
    val microCost = Option.when(s.isMicroMode)(microEstimate(data,event.actorRefId,microView)).flatten
    val relevant = microView.active.filter(e => e.closeEntry || (e.fromPositionMeters < data.arrivalPosition.getOrElse(s.length) &&
      microView.end(e) > data.initialPosition && (e.blockPassage || e.closedLanes.nonEmpty || e.speedFactor < 1)))
    val o = if (s.isMicroMode) observation.copy(entryAllowed = microCost.nonEmpty,
      movementFactor = microCost.map(_.movementFactor).getOrElse(0.0), activeIds = relevant.map(_.id).sorted,
      clearanceTick = Option.when(relevant.nonEmpty && relevant.forall(_.announceClearance))(relevant.map(_.endTick).max))
      else observation
    if (!o.entryAllowed) {
      sendFn(event.actorRefId, event.shardRefId, DisruptionEntryDenied(event.seq, s.from, o),
        EventTypeEnum.DisruptionEntryDenied.toString)
      if (data.nodeCapacityReserved)
        sendFn(s.from, "mobility.actor.Node", model.mobility.entity.event.data.link.LinkCapacityFreedData(linkIdFn(), 1),
          EventTypeEnum.LinkCapacityFreed.toString)
      reportFn(Map("link_id" -> linkIdFn(), "vehicle_id" -> event.actorRefId, "tick" -> tickFn()), "link_disruption_entry_denied")
      false
    } else if (data.requestEntryOffer && (if (s.isMicroMode) relevant.nonEmpty else o.movementFactor < 1.0)) {
      val nominal = microCost.map(_.nominalTravelTicks).getOrElse(nominalTicks(s.registered.size.toLong + 1L))
      val estimated = microCost.map(_.estimatedTravelTicks).getOrElse(math.max(1L, math.ceil(nominal / o.movementFactor).toLong))
      if (data.acceptedEntryOffer.exists(t => t.microSnapshot == s.isMicroMode && t.matches(event.actorRefId, o, estimated))) true
      else {
        val token = EntryOfferToken(event.actorRefId, linkIdFn(), o.activeIds, o.movementFactor, estimated, microSnapshot=s.isMicroMode)
        sendFn(event.actorRefId, event.shardRefId, LinkEntryOffer(event.seq, s.from, s.to, o, nominal, estimated, token),
          EventTypeEnum.LinkEntryOffer.toString)
        if (data.nodeCapacityReserved)
          sendFn(s.from, "mobility.actor.Node", model.mobility.entity.event.data.link.LinkCapacityFreedData(linkIdFn(), 1),
            EventTypeEnum.LinkCapacityFreed.toString)
        reportFn(Map("link_id" -> linkIdFn(), "vehicle_id" -> event.actorRefId, "tick" -> tickFn(),
          "nominal_travel_ticks" -> nominal, "estimated_travel_ticks" -> estimated), "link_entry_offer")
        false
      }
    } else true
  }

  private def microEstimate(data: EnterLinkData, actorId: Long, view: MicroDisruptionView): Option[MicroEntryEstimate] = {
    val s = stateFn()
    val desired = model.mobility.entity.state.model.MicroSpeed.limit(s.speedLimit/3.6,
      data.maxSpeed,data.speedFactor,data.desiredMaxSpeed)
    val usable = (0 until s.lanes).filterNot(l => s.laneConfigurations.exists(c => c.laneId == l &&
      Set("BUS_LANE","BIKE_LANE","EMERGENCY")(c.laneType.toString))).toSet
    val exits = s.laneConnectionIndex.legal(data.nextLinkId).toSet
    val traffic = s.vehiclesByLane.valuesIterator.flatMap(_.iterator)
      .filter(v => v.position > data.initialPosition && v.rearPosition < data.arrivalPosition.getOrElse(s.length)).map(v => math.max(0.0,1.0-v.velocity/desired)).sum
    val queued = s.pendingMicroEntries.count(_.actorId != actorId)
    MicroEntryEstimator.estimate(view,data.initialPosition,data.arrivalPosition.getOrElse(s.length),
      MicroEntryAdmission.lane(s,data,tickFn()),usable,if (exits.isEmpty) usable else exits,
      s.laneChanging.model != model.mobility.entity.state.model.LaneChangingModel.Disabled,
      s.speedLimit/3.6,desired,data.initialVelocity,data.maxAcceleration.getOrElse(2.6),traffic+queued,
      data.reactionTime.getOrElse(1.0)+(data.actorSize+data.minGap.getOrElse(2.0))/desired,
      s.laneChanging.strategicCooldownSeconds,s.microTimeStep*s.microTicksPerGlobalTick)
  }

  private def nominalTicks(cars: Long): Long = {
    val s = stateFn()
    val seconds = s.length / (model.mobility.util.SpeedUtil.linkEntryDensitySpeed(
      length = s.length, capacity = s.capacity, numberOfCars = cars,
      freeSpeed = s.freeSpeed, lanes = s.lanes) / 3.6)
    math.max(1L, math.ceil(seconds / core.util.SimulationClock.current.secondsPerTick).toLong)
  }

  def admitted(event: ActorInteractionEvent): Unit = {
    val s = stateFn()
    if (s.isMicroMode || (s.disruptions.isEmpty && !s.dynamicDisruptionConfig.enabled) || s.disruptedTraversals.exists(_.actorId == event.actorRefId)) return
    val duration = nominalTicks(s.registered.size.toLong)
    s.disruptedTraversals = s.disruptedTraversals :+ MesoDisruptedTraversal(event.actorRefId,
      StringPool.intern(event.shardRefId), tickFn(), duration)
    val o = observation
    if (o.activeIds.nonEmpty) sendFn(event.actorRefId, event.shardRefId, o, EventTypeEnum.DisruptionObservation.toString)
  }

  def check(event: ActorInteractionEvent): Unit = {
    val s = stateFn(); val tick = tickFn()
    val traversal = s.disruptedTraversals.find(_.actorId == event.actorRefId)
    val next = traversal.flatMap(t => RoadDisruption.nextEvaluation(s.disruptions, s.lanes, t.entryTick, t.nominalTicks, tick))
    val ready = traversal.exists(t => RoadDisruption.progress(s.disruptions, s.lanes, t.entryTick, tick) + 1e-9 >= t.nominalTicks)
    sendFn(event.actorRefId, event.shardRefId, DisruptedTraversalStatus(event.seq, ready, next.filter(_ > tick)),
      EventTypeEnum.DisruptedTraversalStatus.toString)
  }

  def onTick(): Option[Long] = {
    val s = stateFn(); val tick = tickFn()
    if (s.disruptions.nonEmpty && s.disruptionLastNotifiedTick != tick &&
      s.disruptions.exists(e => e.beginTick == tick || e.endTick == tick)) {
      s.disruptionLastNotifiedTick = tick
      val o = observation
      s.disruptedTraversals.filter(t => s.isMesoMode && s.registered.containsActor(t.actorId)).foreach { traversal =>
        if (s.dynamicDisruptionConfig.enabled) {
          val next = RoadDisruption.nextEvaluation(s.disruptions, s.lanes, traversal.entryTick,
            traversal.nominalTicks, tick).getOrElse(Long.MaxValue)
          sendFn(traversal.actorId, traversal.shardId, DisruptedTraversalTiming(traversal.entryTick, next, o),
            DynamicRoadEventType.DisruptedTraversalTiming.toString)
        } else sendFn(traversal.actorId, traversal.shardId, o, EventTypeEnum.DisruptionObservation.toString)
      }
      reportFn(Map("link_id" -> linkIdFn(), "tick" -> tick, "active_disruptions" -> o.activeIds.mkString(","),
        "movement_factor" -> o.movementFactor, "entry_allowed" -> o.entryAllowed), "link_disruption_changed")
    }
    RoadDisruption.nextBoundary(s.disruptions, tick)
  }

  def observeMicro(tick: Long): Unit = {
    val s = stateFn()
    if (s.disruptions.isEmpty || !s.isMicroMode) return
    val view = new MicroDisruptionView(s.disruptions, s.lanes, s.length, tick.toDouble)
    val old = s.microDisruptionKnowledge.map(k => k.actorId -> k.activeIds).toMap
    val knowledge = s.vehiclesByLane.toList.sortBy(_._1).flatMap { case (lane, vehicles) => vehicles.toList.map { v =>
      val seen = view.visible(lane, v.position, v.rearPosition)
      val ids = seen.map(_.id).sorted
      if (ids != old.getOrElse(v.actorId, Nil)) {
        val known = new MicroDisruptionView(seen, s.lanes, s.length, tick.toDouble)
        val clearance = Option.when(seen.nonEmpty && seen.forall(_.announceClearance))(seen.map(_.endTick).max)
        sendFn(v.actorId, v.shardId, DisruptionObservation(linkIdFn(), tick,
          known.entryAllowed(v.position, s.length), known.entryFactor(v.position, s.length), ids, clearance),
          EventTypeEnum.DisruptionObservation.toString)
      }
      MicroDisruptionKnowledge(v.actorId, ids)
    }}
    s.microDisruptionKnowledge = knowledge
  }

  def registerNextBoundary(): Unit = RoadDisruption.nextBoundary(stateFn().disruptions, tickFn()).foreach(scheduleFn)
}
