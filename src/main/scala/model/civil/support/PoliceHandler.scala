package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.coupling.mobility.PoliceMobilityPort
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.RequestCivilArrest

final class PoliceHandler(port: PoliceMobilityPort) {
  private def after(delta: Long): Long = Math.addExact(port.tick, delta)
  private def nextWake(mobility: Long): Long = {
    val p = port.police
    val action = p.nextActionTick.orElse(Option.when(port.tick < p.config.actionStartTick)(p.config.actionStartTick))
    (action.filter(t => t > port.tick && t < p.config.actionEndTick).toList ++
      Option.when(port.tick < p.config.actionEndTick)(p.config.actionEndTick)).foldLeft(mobility)(math.min)
  }

  private def act(): Unit = {
    val p = port.police
    val c = p.config
    if (!c.enabled || !port.canAct || port.nodeId.isEmpty || port.tick < c.actionStartTick ||
        port.tick >= c.actionEndTick || p.nextActionTick.exists(_ > port.tick)) return
    val requestId = Math.addExact(p.requestId, 1L)
    val seed = c.seed ^ port.id ^ (requestId * 0x9e3779b97f4a7c15L)
    port.updatePolice(p.copy(requestId = requestId,
      nextActionTick = Some(after(math.min(c.actionIntervalTicks, c.actionEndTick - port.tick)))))
    if (CivilRandom.unit(seed) < c.arrestProbability) {
      val duration = if (c.lemos.nonEmpty) CivilRandom.durationIncludingZero(seed ^ 0x632be59bd9b4e019L, c.minimumJailTicks, c.maximumJailTicks)
        else CivilRandom.duration(seed ^ 0x632be59bd9b4e019L, c.minimumJailTicks, c.maximumJailTicks)
      port.updatePolice(port.police.copy(pendingAction = Some(PolicePendingAction(requestId, port.nodeId.get, port.tick))))
      port.requestArrest(RequestCivilArrest(requestId, port.nodeId.get, c.vision, c.requireSameNode,
        c.targetSelection, seed, duration, confrontationTicks = c.lemos.map(_.confrontationTicks).getOrElse(0L),
        lemosCapture = c.lemos.nonEmpty))
    }
  }

  def activityWaiting(departure: Long): Long = {
    if (!port.police.config.enabled || !port.canAct) return departure
    port.updatePolice(port.police.copy(mobilityWakeTick = Some(departure)))
    port.publishPresence(stationary = true)
    act()
    nextWake(departure)
  }

  def beforeMobilityWake(): Option[Long] = {
    if (port.police.busyUntilTick.exists(_ > port.tick)) return port.police.busyUntilTick
    if (port.police.busyUntilTick.nonEmpty) {
      port.updatePolice(port.police.copy(busyUntilTick = None))
      port.publishPresence(stationary = true)
      port.report(Map("tick" -> port.tick), "police_confrontation_finished")
    }
    if (!port.police.config.enabled || !port.canAct) return None
    port.publishPresence(stationary = true)
    act()
    if (port.police.pendingAction.nonEmpty) return None
    if (port.police.routineFinished) return planFinished()
    port.police.mobilityWakeTick match {
      case Some(wake) if port.tick < wake => Some(nextWake(wake))
      case _ =>
        port.updatePolice(port.police.copy(mobilityWakeTick = None))
        None
    }
  }

  def outcomeReceived(outcome: CivilArrestOutcome): Long = {
    val busy = Option.when(outcome.accepted)(outcome.confrontationUntilTick).flatten.filter(_ > port.tick)
    port.updatePolice(port.police.copy(lastOutcome = Some(outcome), busyUntilTick = busy))
    if (busy.nonEmpty) {
      port.publishPresence(stationary = true)
      port.report(Map("tick" -> port.tick, "until_tick" -> busy.get), "police_confrontation_started")
    }
    port.report(Map("tick" -> port.tick, "accepted" -> outcome.accepted, "reason" -> outcome.reason.toString,
      "arrest_id" -> outcome.arrestId.getOrElse(""), "release_tick" -> outcome.releaseTick.getOrElse(-1L)), "police_arrest_result")
    beforeMobilityWake().getOrElse(after(1))
  }

  def planFinished(): Option[Long] = {
    val p = port.police
    val c = p.config
    if (!c.enabled || !c.keepAliveAfterPlan || port.nodeId.isEmpty || port.tick >= c.actionEndTick) return None
    port.updatePolice(p.copy(routineFinished = true))
    if (port.tick < c.actionStartTick) {
      port.updatePolice(port.police.copy(mobilityWakeTick = Some(c.actionStartTick)))
      return Some(c.actionStartTick)
    }
    if (c.patrolNodes.nonEmpty) {
      val index = Math.floorMod(p.patrolIndex, c.patrolNodes.size)
      val destination = c.patrolNodes(index)
      if (port.beginPatrol(destination, c.patrolDwellTicks)) {
        port.updatePolice(port.police.copy(routineFinished = false, patrolIndex = (index + 1) % c.patrolNodes.size,
          mobilityWakeTick = Some(after(1))))
        return Some(after(1))
      }
      port.report(Map("tick" -> port.tick, "destination_node_id" -> destination), "police_patrol_route_unavailable")
    }
    val retry = after(math.min(c.patrolRetryTicks, c.actionEndTick - port.tick))
    port.updatePolice(port.police.copy(mobilityWakeTick = Some(retry)))
    Some(nextWake(retry))
  }
}
