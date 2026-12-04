package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.disruption.*

object CivilRoadCoupling {
  def key(rule: String, link: Long): String = s"civil-road:$rule:$link"
  def count(state: CivilEnvironmentState, rule: CivilRoadRule, now: Long): Int = {
    val nodes = rule.nodeIds.toSet
    state.members.iterator.count { case (member, history) =>
      val held = state.custody.get(member).exists(_.beganTick < now)
      !held && history.find(_.tick < now).exists(p => p.stationary && p.phase == ParticipationPhase.Present &&
        p.status != CivilStatus.Detained && nodes(p.nodeId) &&
        (rule.count == CivilOccupancyCount.AllPresent || p.status == CivilStatus.Active))
    }
  }

  def evaluate(old: CivilRoadRuleState, rule: CivilRoadRule, count: Int, now: Long,
    config: CivilRoadConfig): CivilRoadRuleState = {
    if (now >= config.endTick || old.disabledByError) return old.copy(active = false, aboveSince = None, belowSince = None)
    if (!old.active) {
      val since = Option.when(count >= rule.activationCount)(old.aboveSince.getOrElse(now))
      if (since.exists(t => now - t >= rule.activationHoldTicks))
        old.copy(active = true, activatedTick = Some(Math.addExact(now, config.activationDelayTicks)), aboveSince = None, belowSince = None)
      else old.copy(aboveSince = since, belowSince = None)
    } else {
      val since = Option.when(count <= rule.clearanceCount)(old.belowSince.getOrElse(now))
      val minimumPassed = old.activatedTick.forall(t => BigInt(now) >= BigInt(t) + rule.minimumActiveTicks)
      if (minimumPassed && since.exists(t => now - t >= rule.clearanceHoldTicks))
        old.copy(active = false, belowSince = None, aboveSince = None)
      else old.copy(belowSince = since, aboveSince = None)
    }
  }
}

final class CivilRoadCoupling(
  stateFn: () => CivilEnvironmentState,
  setStateFn: CivilEnvironmentState => Unit,
  tickFn: () => Long,
  sendFn: (CivilRoadTarget, OwnedDisruptionUpdate) => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  private def config: CivilRoadConfig = stateFn().roadCoupling.get

  def onTick(): Option[Long] = {
    val c = config
    val now = tickFn()
    if (!c.enabled) return None
    if (now < c.beginTick) return Some(c.beginTick)
    c.rules.foreach { rule =>
      val s = stateFn()
      val old = s.roadRules.getOrElse(rule.id, CivilRoadRuleState())
      val occupancy = CivilRoadCoupling.count(s, rule, now)
      var current = CivilRoadCoupling.evaluate(old, rule, occupancy, now, c)
      val targets = rule.targets.filter { target =>
        val key = CivilRoadCoupling.key(rule.id, target.linkId)
        !s.roadPending.contains(key) && (c.retryRejectedUpdates || !s.roadRejections.contains(key)) &&
          (current.active || s.roadApplied.get(key).exists(_.active))
      }
      if (targets.nonEmpty) current = current.copy(revision = Math.addExact(current.revision, 1L))
      var pending = s.roadPending
      val effective = Math.addExact(now, c.activationDelayTicks)
      targets.foreach { target =>
        val update = OwnedDisruptionUpdate(rule.id, current.revision, effective,
          Option.when(current.active)(Math.addExact(now, c.leaseTicks)), Option.when(current.active)(rule.restriction))
        pending = pending.updated(CivilRoadCoupling.key(rule.id, target.linkId), CivilRoadPending(rule.id, target, update))
      }
      setStateFn(s.copy(roadRules = s.roadRules.updated(rule.id, current), roadPending = pending))
      if (old.active != current.active)
        reportFn(Map("tick" -> now, "rule_id" -> rule.id, "occupancy" -> occupancy,
          "active" -> current.active, "effective_tick" -> effective), "civil_road_occupancy_changed")
      targets.foreach { target => sendFn(target, pending(CivilRoadCoupling.key(rule.id, target.linkId)).update) }
    }
    nextWake()
  }

  def nextWake(): Option[Long] = {
    val c = config
    val now = tickFn()
    if (!c.enabled) None
    else if (now < c.beginTick) Some(c.beginTick)
    else if (now < c.endTick) Some(Math.addExact(now, math.min(c.intervalTicks, c.endTick - now)))
    else {
      val needClearance = stateFn().roadApplied.exists { case (key, applied) =>
        applied.active && !stateFn().roadPending.contains(key) &&
          (c.retryRejectedUpdates || !stateFn().roadRejections.contains(key))
      }
      Option.when(needClearance)(Math.addExact(now, 1L))
    }
  }

  def acknowledged(key: String, ack: OwnedDisruptionAck): Unit = {
    val s = stateFn()
    val pending = s.roadPending(key)
    val rule = s.roadRules(pending.ruleId)
    if (ack.accepted) {
      setStateFn(s.copy(roadPending = s.roadPending - key,
        roadApplied = s.roadApplied.updated(key, CivilRoadApplied(pending.update.restriction.nonEmpty, ack.appliedRevision)),
        roadRules = s.roadRules.updated(pending.ruleId, rule.copy(revision = math.max(rule.revision, ack.appliedRevision))),
        roadRejections = s.roadRejections - key))
    } else {
      setStateFn(s.copy(roadPending = s.roadPending - key,
        roadRejections = s.roadRejections.updated(key, ack.reason),
        roadRules = s.roadRules.updated(pending.ruleId, rule.copy(disabledByError = !config.retryRejectedUpdates))))
    }
    reportFn(Map("tick" -> tickFn(), "rule_id" -> pending.ruleId, "link_id" -> pending.target.linkId,
      "revision" -> ack.revision, "accepted" -> ack.accepted, "reason" -> ack.reason.toString), "civil_road_update_result")
  }
}
