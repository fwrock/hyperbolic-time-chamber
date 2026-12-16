package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.*

trait HarImpactPort {
  def config: Option[HarImpactConfig]
  def hits: HarImpactState
  def updateHits(s: HarImpactState): Unit
  def tick: Long
  def selfEntity: SpatialEntityRef
  def available: Boolean
  def vision: Option[SpatialVisionConfig]
  def topology: SpatialTopology
  def query(domain: SpatialDomainRef, request: SpatialDomainObservationRequest): Unit
  def reply(route: HarImpactRoute, response: HarPhysicalAttackReply): Unit
  def damaged(amount: Double): Unit
  def report(data: Map[String, Any], label: String): Unit
}

object HarImpactInterning {
  def state(s: HarImpactState): HarImpactState = s.copy(
    receipts = s.receipts.map(r => r.copy(attacker = HarTeamInterning.ref(r.attacker))),
    pending = s.pending.map(p => p.copy(routes = p.routes.map(r => r.copy(attacker = HarTeamInterning.ref(r.attacker))),
      spatial = p.spatial.copy(observer = p.spatial.observer.copy(classType = org.interscity.htc.core.util.str.StringPool.intern(p.spatial.observer.classType)),
        replies = p.spatial.replies.map(r => r.copy(placements = r.placements.map(q => q.copy(entity = q.entity.copy(
          classType = org.interscity.htc.core.util.str.StringPool.intern(q.entity.classType))))))))))
}

/** The receiver verifies both bodies against the same authoritative past spatial snapshot. */
final class HarImpactHandler(port: HarImpactPort) {
  private def answer(route: HarImpactRoute, c: HarPhysicalAttack, result: HarAttackResult): Unit =
    port.reply(route, HarPhysicalAttackReply(route.requestSeq, c.sequence, c.asOfTick, result))
  def requested(raw: CivilEntityRef, c: HarPhysicalAttack, requestSeq: Long): Unit = {
    val source = HarTeamInterning.ref(raw); val route = HarImpactRoute(source, requestSeq); val s = port.hits
    val previous = s.receipts.find(_.attacker.key == source.key)
    if (!CivilActorClasses.isCivilian(source.classType)) { answer(route, c, HarAttackResult.Invalid); return }
    if (previous.exists(_.command == c)) { answer(route, c, previous.get.result); return }
    if (previous.exists(_.command.sequence >= c.sequence)) { answer(route, c, HarAttackResult.Stale); return }
    s.pending.find(_.routes.head.attacker.key == source.key) match {
      case Some(p) if p.command == c && p.routes.contains(route) => return
      case Some(p) if p.command == c && p.routes.size < 8 =>
        port.updateHits(s.copy(pending = s.pending.map(v => if (v.id == p.id) v.copy(routes = v.routes :+ route) else v))); return
      case Some(_) => answer(route, c, HarAttackResult.Busy); return
      case None => ()
    }
    if (port.config.isEmpty || !port.available || port.vision.isEmpty) { answer(route, c, HarAttackResult.Disabled); return }
    val cfg = port.config.get
    if (c.asOfTick != port.tick - 1 || c.rangeMeters > cfg.contactRangeMeters) { answer(route, c, HarAttackResult.Invalid); return }
    if (s.pending.size >= cfg.maxPending || (previous.isEmpty &&
        (s.receipts.map(_.attacker.key) ++ s.pending.map(_.routes.head.attacker.key)).distinct.size >= cfg.maxAttackers)) {
      answer(route, c, HarAttackResult.BudgetExceeded); return
    }
    val id = Math.addExact(s.sequence, 1)
    val vision = port.vision.get.copy(rangeMeters = c.rangeMeters)
    SpatialPerception.prepare(id, port.tick, port.selfEntity, c.targetPosition, vision, port.topology) match {
      case Left(_) => answer(route, c, HarAttackResult.Unavailable)
      case Right(spatial) =>
        port.updateHits(s.copy(sequence = id, pending = s.pending :+ HarImpactPending(id, c, Vector(route), spatial)))
        spatial.domains.foreach(d => port.query(d, SpatialDomainObservationRequest(id, c.asOfTick, port.selfEntity,
          c.targetPosition, c.rangeMeters, vision.maxEntities, vision.topology.topologySha256)))
    }
  }
  def domainReplied(r: SpatialDomainObservationReply): Unit = {
    val p = port.hits.pending.find(_.id == r.observationId).get
    val spatial = p.spatial.copy(replies = p.spatial.replies :+ r)
    if (spatial.replies.size < spatial.domains.size) {
      port.updateHits(port.hits.copy(pending = port.hits.pending.map(v => if (v.id == p.id) v.copy(spatial = spatial) else v)))
    } else {
      val seen = SpatialPerception.finish(spatial, port.topology)
      val result = if (!port.available) HarAttackResult.Disabled
        else if (seen.status != SpatialObservationStatus.Complete) HarAttackResult.Unavailable
        else if (!seen.visible.exists(v => HarTeamInterning.ref(CivilEntityRef(v.entity.id, v.entity.classType)).key == p.routes.head.attacker.key)) HarAttackResult.OutOfRange
        else if (!(port.hits.totalDamage + p.command.damage).isFinite) HarAttackResult.Invalid
        else HarAttackResult.Hit
      val damage = if (result == HarAttackResult.Hit) p.command.damage else 0.0
      val next = port.hits.copy(pending = port.hits.pending.filterNot(_.id == p.id),
        receipts = port.hits.receipts.filterNot(_.attacker.key == p.routes.head.attacker.key) :+
          HarImpactReceipt(p.routes.head.attacker, p.command, result), totalDamage = port.hits.totalDamage + damage)
      require(next.totalDamage.isFinite, "HAR cumulative damage overflow")
      port.updateHits(next)
      if (damage > 0) port.damaged(damage)
      p.routes.foreach(answer(_, p.command, result))
      port.report(Map("tick" -> port.tick, "as_of_tick" -> p.command.asOfTick, "attacker_id" -> p.routes.head.attacker.id,
        "attack_sequence" -> p.command.sequence, "result" -> result.toString, "damage" -> damage,
        "total_damage" -> next.totalDamage), "har_physical_impact")
    }
  }
}
