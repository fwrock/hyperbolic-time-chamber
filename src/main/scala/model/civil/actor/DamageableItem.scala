package org.interscity.htc.model.civil.actor

import org.interscity.htc.core.actor.SimulationBaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.str.{StringPool, StringUtil}
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.walking.*

class DamageableItem(properties: Properties) extends SimulationBaseActor[DamageableItemState](properties) {
  private def domainClass(d: SpatialDomainRef): String = s"${ModelBindings.active.namespace}.actor.${d.kind}"
  private def selfEntity = SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.DamageableItem), getEntityId.toLong)
  protected def itemTopology(config: SpatialLinkConfig): SpatialTopology =
    SpatialTopologyResources.get(org.interscity.htc.core.change.ChangeRuntime(context.system).current, config)
  private def topology = itemTopology(state.topology)
  private def fromDomain(e: ActorInteractionEvent, d: SpatialDomainRef): Boolean = e.actorRefId == d.id &&
    StringUtil.getModelClassName(e.actorClassType) == StringUtil.getModelClassName(domainClass(d))
  private def impactKey(id: Long, d: SpatialDomainRef): String = s"har-impact:$id:${d.kind}:${d.id}"
  private lazy val impacts = new HarImpactHandler(new HarImpactPort {
    def config = Some(state.impact)
    def hits = state.hits
    def updateHits(s: HarImpactState): Unit = state = state.copy(hits = s)
    def tick = currentTick
    def selfEntity = DamageableItem.this.selfEntity
    def available = state.phase == HarItemPhase.Active && currentTick < state.endTick
    def vision = Some(SpatialVisionConfig(state.topology, state.impact.contactRangeMeters))
    def topology = DamageableItem.this.topology
    def query(d: SpatialDomainRef, q: SpatialDomainObservationRequest): Unit =
      requestInteraction(d.id, domainClass(d), q, SpatialPerception.RequestKind, impactKey(q.observationId, d), "HarImpactDomainReply")
    def reply(route: HarImpactRoute, response: HarPhysicalAttackReply): Unit =
      sendMessageTo(route.attacker.id, route.attacker.classType, response, "HarPhysicalAttackReply", route.attacker.actorType)
    def damaged(amount: Double): Unit = {
      val resistance = state.remainingResistance.getOrElse(state.resistance) - amount
      state = state.copy(remainingResistance = Some(resistance))
      if (resistance < 0) release()
    }
    def report(data: Map[String, Any], label: String): Unit = DamageableItem.this.report(data + ("target_id" -> getEntityId), label)
  })
  override protected def internStateStrings(s: DamageableItemState): DamageableItemState = s.copy(
    topology = s.topology.copy(topologyId = StringPool.intern(s.topology.topologyId), topologySha256 = StringPool.intern(s.topology.topologySha256)),
    hold = s.hold.map(h => h.copy(placement = h.placement.copy(entity = h.placement.entity.copy(classType = StringPool.intern(h.placement.entity.classType))))),
    hits = HarImpactInterning.state(s.hits))
  private def release(): Unit = if (state.phase != HarItemPhase.Releasing && state.generation > 0) {
    state = state.copy(phase = HarItemPhase.Releasing)
    requestInteraction(state.domain.id, domainClass(state.domain), CancelSpatialWalk(state.generation),
      SpatialWalkEventType.SpatialWalkCommand.toString, "har-item-release", SpatialWalkEventType.SpatialWalkReply.toString)
  }
  override def actSpontaneous(event: SpontaneousEvent): Unit = {
    require(org.interscity.htc.core.util.SimulationClock.current.secondsPerTick == 1, "HAR item requires one-second ticks")
    if (currentTick >= state.endTick) {
      if (state.hold.nonEmpty || state.phase == HarItemPhase.Admitting) release()
      else if (state.phase != HarItemPhase.Releasing) state = state.copy(phase = HarItemPhase.Closed)
    } else if (state.phase == HarItemPhase.Waiting ||
        (state.phase == HarItemPhase.Removed && state.nextWakeTick.exists(_ <= currentTick))) {
      val generation = Math.addExact(state.generation, 1)
      state = state.copy(phase = HarItemPhase.Admitting, generation = generation, remainingResistance = Some(state.resistance), nextWakeTick = None)
      val route = SpatialWalkRoute(0, Vector(state.position), 1, originDomain = Some(state.domain), holdAtDestination = true)
      requestInteraction(state.domain.id, domainClass(state.domain), BeginSpatialWalk(generation, state.linkEndpoints.map(_.originNodeId).getOrElse(state.domain.id),
        state.linkEndpoints.map(_.destinationNodeId).getOrElse(state.domain.id), route),
        SpatialWalkEventType.SpatialWalkCommand.toString, "har-item-admission", SpatialWalkEventType.SpatialWalkReply.toString)
    }
    onFinishSpontaneous(Option.unless(state.phase == HarItemPhase.Closed)(Math.addExact(currentTick, 1)))
  }
  override protected def isKnownSupersededReply(e: ActorInteractionEvent): Boolean = e.data match {
    case r: SpatialWalkReply => !isAwaitingReply("har-item-admission", SpatialWalkEventType.SpatialWalkReply.toString, r.requestSeq) &&
      !isAwaitingReply("har-item-release", SpatialWalkEventType.SpatialWalkReply.toString, r.requestSeq)
    case r: SpatialDomainObservationReply => !isAwaitingReply(impactKey(r.observationId, r.domain), "HarImpactDomainReply", r.requestSeq)
    case _ => super.isKnownSupersededReply(e)
  }
  override def actInteractWith(e: ActorInteractionEvent): Unit = e.data match {
    case c: HarPhysicalAttack => impacts.requested(CivilEntityRef(e.actorRefId, e.actorClassType), c, e.seq)
    case r: SpatialDomainObservationReply if state.hits.pending.exists(p => p.id == r.observationId &&
        p.spatial.asOfTick == r.asOfTick && p.spatial.domains.contains(r.domain) && !p.spatial.replies.exists(_.domain == r.domain)) &&
        fromDomain(e, r.domain) && matchesAwaitedReply(impactKey(r.observationId, r.domain), "HarImpactDomainReply", r.requestSeq) =>
      consumeAwaitedReply(impactKey(r.observationId, r.domain)); impacts.domainReplied(r)
    case r: SpatialWalkReply if fromDomain(e, state.domain) && r.generation == state.generation &&
        matchesAwaitedReply("har-item-release", SpatialWalkEventType.SpatialWalkReply.toString, r.requestSeq) =>
      consumeAwaitedReply("har-item-release")
      require(Set(SpatialWalkStatus.Cancelled, SpatialWalkStatus.Completed)(r.status), "HAR item release was rejected")
      state = state.copy(hold = None, phase = if (currentTick >= state.endTick) HarItemPhase.Closed else HarItemPhase.Removed,
        nextWakeTick = Some(Math.addExact(currentTick, state.respawnDelayTicks)))
      report(Map("tick" -> currentTick, "item_id" -> getEntityId, "generation" -> state.generation,
        "respawn_tick" -> state.nextWakeTick.get, "reason" -> (if (state.remainingResistance.exists(_ < 0)) "exhausted" else "window-ended")), "har_item_removed")
    case r: SpatialWalkReply if fromDomain(e, state.domain) && r.generation == state.generation &&
        matchesAwaitedReply("har-item-admission", SpatialWalkEventType.SpatialWalkReply.toString, r.requestSeq) =>
      consumeAwaitedReply("har-item-admission")
      if (state.phase == HarItemPhase.Admitting && r.status != SpatialWalkStatus.Started) {
        state = state.copy(phase = HarItemPhase.Waiting)
        report(Map("tick" -> currentTick, "item_id" -> getEntityId, "status" -> r.status.toString), "har_item_admission_blocked")
      }
    case u: SpatialWalkUpdate if fromDomain(e, state.domain) && u.generation == state.generation && u.completed &&
        state.phase == HarItemPhase.Admitting && u.placement.entity == selfEntity =>
      state = state.copy(phase = HarItemPhase.Active, hold = Some(SpatialActivityHold(state.domain, u.generation, u.placement)))
      report(Map("tick" -> currentTick, "item_id" -> getEntityId, "generation" -> state.generation,
        "resistance" -> state.resistance), "har_item_placed")
    case _ => ()
  }
}
