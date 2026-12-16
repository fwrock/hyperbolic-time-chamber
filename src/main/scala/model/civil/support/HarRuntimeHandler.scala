package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*

trait HarRuntimePort {
  def civil: CivilState
  def updateCivil(s: CivilState): Unit
  def tick: Long
  def eligible: Boolean
  def physicalReady: Boolean
  def observation: Option[SpatialObservation]
  def query(target: CivilEntityRef, request: HarObserveCivilSignal): Unit
  def selfRef: CivilEntityRef = throw new UnsupportedOperationException("HAR self identity unavailable")
  def queryPolice(target: CivilEntityRef, request: HarObservePoliceMission): Unit =
    throw new UnsupportedOperationException("HAR police mission perception unavailable")
  def surround(observation: SpatialObservation): HarSurroundObservation = HarSurroundObservation()
  def completed(): Unit
  def report(data: Map[String, Any], label: String): Unit
}

object HarRuntimeFrame {
  def observedOtherArrests(c: HarRuntimeConfig, seen: SpatialObservation, replies: Vector[HarCivilSignalReply],
    self: Option[CivilEntityRef], missions: Vector[HarPoliceMissionReply]): Vector[HarCaptureAssignment] = {
    if (!c.otherArrestPerception || self.isEmpty) return Vector.empty
    val visible = seen.visible.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)).key).toSet
    val participants = replies.filter(r => r.status == HarCivilSignalStatus.Complete && r.mode.nonEmpty && visible(r.civilian.key))
      .map(_.civilian.key).toSet
    missions.filter(r => r.status == HarSampleStatus.Complete && visible(r.officer.key)).flatMap(_.capture)
      .filter(m => m.target.key != HarTeamInterning.ref(self.get).key && participants(m.target.key))
      .distinct.sortBy(m => (m.worker.key, m.generation))
  }
  def build(c: HarRuntimeConfig, seen: SpatialObservation, replies: Vector[HarCivilSignalReply],
    self: Option[CivilEntityRef] = None, missions: Vector[HarPoliceMissionReply] = Vector.empty, surround: HarSurroundObservation = HarSurroundObservation()): HarFrame = {
    val police = seen.visible.filter(p => CivilActorClasses.isPolice(p.entity.classType))
    val participants = replies.filter(_.status == HarCivilSignalStatus.Complete)
    val active = participants.count(_.mode.contains(HarMode.Violent)) + 1
    val ratio = police.size.toDouble / active
    val effective = if (c.riskFormula == EpsteinRiskFormula.NetLogoFloor) math.floor(ratio) else ratio
    val probability = -math.expm1(-c.arrestScale * effective)
    val contacts = police.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)))
    val incursion = police.zip(contacts).filter((p, _) => p.footprint.pose.position.distance(seen.origin) < 2.1)
      .map((_, r) => HarPoliceEvent(s"incursion:${r.key}", HarEventKind.SpatialIncursion, Some(r)))
    val outnumbered = Option.when(police.size >= 3L * (participants.size + 1))(
      HarPoliceEvent("outnumbered", HarEventKind.Outnumbered)).toVector
    val positions = police.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)).key -> p.footprint.pose.position).toMap
    val captureEvents = (if (c.captureTeamPerception) missions else Vector.empty).filter(_.capture.nonEmpty).groupBy(r => (r.capture.get.worker.key, r.capture.get.generation))
      .valuesIterator.flatMap { members =>
        val mission = members.head.capture.get
        val direct = self.exists(s => HarTeamInterning.ref(s).key == mission.target.key)
        val approaching = members.exists(r => r.previousPosition.exists(previous =>
          positions(r.officer.key).distance(seen.origin) < previous.distance(seen.origin)))
        if (direct) Some(HarPoliceEvent(s"being:${mission.worker.id}:${mission.generation}", HarEventKind.BeingArrested))
        else Option.when(approaching)(HarPoliceEvent(s"feeling:${mission.worker.id}:${mission.generation}", HarEventKind.FeelingArrested))
      }.toVector.sortBy(_.id)
    val enclosure = Option.when(surround.surrounded)(HarPoliceEvent("surrounded", HarEventKind.Surrounded)).toVector
    HarFrame(seen.asOfTick, probability, events = incursion ++ outnumbered ++ captureEvents ++ enclosure,
      metPolice = contacts, surrounded = surround.surrounded,
      arrestOtherAround = observedOtherArrests(c, seen, replies, self, missions).nonEmpty)
  }
}

final class HarRuntimeHandler(port: HarRuntimePort) {
  private def set(s: HarRuntimeState): Unit = port.updateCivil(port.civil.copy(harRuntime = s))
  private def terminal: Boolean = Set(HarRuntimePhase.Suspended, HarRuntimePhase.Completed)(port.civil.harRuntime.phase)
  private def suspend(reason: String): Unit = {
    set(port.civil.harRuntime.copy(phase = HarRuntimePhase.Suspended, pending = None, nextTick = None, failure = Some(reason)))
    port.report(Map("tick" -> port.tick, "reason" -> reason), "har_runtime_suspended")
  }
  private def completeWindow(): Unit = {
    if (!terminal) {
      set(port.civil.harRuntime.copy(phase = HarRuntimePhase.Completed, nextTick = None))
      port.report(Map("tick" -> port.tick), "har_runtime_completed")
    }
  }
  def activityWaiting(departure: Long): Long = {
    if (!port.eligible || terminal) return departure
    val c = port.civil.config.harRuntime.get
    val wake = math.max(Math.addExact(port.tick, 1), c.startTick)
    set(port.civil.harRuntime.copy(mobilityWakeTick = Some(departure), nextTick = Some(wake)))
    math.min(departure, math.min(wake, c.endTick))
  }
  def schedule(native: Option[Long]): Option[Long] = {
    val s = port.civil.harRuntime
    if (!port.eligible) {
      if (s.phase == HarRuntimePhase.Running) completeWindow()
      return native
    }
    if (s.mobilityWakeTick.exists(_ <= port.tick)) {
      completeWindow()
      set(port.civil.harRuntime.copy(mobilityWakeTick = None))
      native
    } else (native ++ s.mobilityWakeTick ++ port.civil.harRuntime.nextTick.filter(_ > port.tick)).minOption
  }
  def beforeWake(): Unit = {
    val s = port.civil.harRuntime
    if (!port.eligible || terminal || s.pending.nonEmpty || s.lastWakeTick == port.tick) return
    val c = port.civil.config.harRuntime.get
    if (port.tick >= c.endTick) { completeWindow(); return }
    if (port.tick < c.startTick || s.nextTick.exists(_ > port.tick)) return
    set(s.copy(lastWakeTick = port.tick, nextTick = Some(Math.addExact(port.tick, 1))))
    val seen = port.observation.filter(o => port.physicalReady && o.asOfTick == port.tick - 1 && o.status == SpatialObservationStatus.Complete)
    if (seen.isEmpty) {
      if (s.phase == HarRuntimePhase.Running) suspend("ObservationUnavailable")
      else port.report(Map("tick" -> port.tick), "har_runtime_waiting")
      return
    }
    if (port.civil.harState.flatMap(_.lastFrame).exists(_.tick != seen.get.asOfTick - 1)) { suspend("SkippedCycle"); return }
    if (c.attack.exists(a => seen.get.visible.count(p => CivilActorClasses.isPolice(p.entity.classType) ||
        CivilActorClasses.isDamageableItem(p.entity.classType)) > a.maxTargets)) { suspend("BudgetExceeded"); return }
    val citizens = seen.get.visible.filter(p => CivilActorClasses.isCivilian(p.entity.classType))
      .map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)))
    if (citizens.size > c.maxObservedCivilians) { suspend("BudgetExceeded"); return }
    val police = if (!c.captureTeamPerception && !c.otherArrestPerception) Vector.empty else seen.get.visible.filter(p => CivilActorClasses.isPolice(p.entity.classType))
      .map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)))
    if (police.size > c.maxObservedPolice) { suspend("BudgetExceeded"); return }
    set(port.civil.harRuntime.copy(pending = Some(HarRuntimePending(seen.get, citizens, police = police))))
    if (citizens.isEmpty && police.isEmpty) evaluate()
    else {
      citizens.foreach(r => port.query(r, HarObserveCivilSignal(seen.get.asOfTick)))
      police.foreach(r => port.queryPolice(r, HarObservePoliceMission(seen.get.asOfTick)))
    }
  }
  def replied(raw: HarCivilSignalReply): Unit = {
    val s = port.civil.harRuntime; val p = s.pending.get
    val reply = raw.copy(civilian = HarTeamInterning.ref(raw.civilian))
    val next = p.copy(replies = p.replies :+ reply)
    set(s.copy(pending = Some(next)))
    if (next.replies.size == next.civilians.size && next.missions.size == next.police.size) { evaluate(); port.completed() }
  }
  def missionReplied(raw: HarPoliceMissionReply): Unit = {
    val s = port.civil.harRuntime; val p = s.pending.get
    val reply = raw.copy(officer = HarTeamInterning.ref(raw.officer), capture = raw.capture.map(_.interned))
    val next = p.copy(missions = p.missions :+ reply)
    set(s.copy(pending = Some(next)))
    if (next.replies.size == next.civilians.size && next.missions.size == next.police.size) { evaluate(); port.completed() }
  }
  private def evaluate(): Unit = {
    val s = port.civil.harRuntime; val p = s.pending.get
    val malformed = p.replies.exists(r => Set(HarCivilSignalStatus.Unavailable, HarCivilSignalStatus.Invalid)(r.status) ||
      (r.status == HarCivilSignalStatus.Complete && r.mode.isEmpty))
    if (malformed) { suspend("CivilSignalUnavailable"); return }
    if (p.missions.exists(_.status != HarSampleStatus.Complete)) { suspend("PoliceMissionUnavailable"); return }
    val groups = p.missions.flatMap(_.capture).groupBy(c => (c.worker.key, c.generation))
    if (groups.values.exists(_.distinct.size > 1)) { suspend("PoliceMissionInconsistent"); return }
    val config = port.civil.config.harRuntime.get
    val surround = if (config.surround.nonEmpty) port.surround(p.observation) else HarSurroundObservation()
    val rawFrame = HarRuntimeFrame.build(config, p.observation, p.replies,
      Option.when(config.captureTeamPerception || config.otherArrestPerception)(port.selfRef), p.missions, surround)
    val knownPolice = port.civil.harState.get.policeLiking.map(_.officer.key).toSet ++ rawFrame.metPolice.map(_.key)
    val frame = rawFrame.copy(perceivedEmotions = config.contagion.toVector.flatMap(c =>
      HarSocialPolicy.contagion(c, p.observation, p.replies, knownPolice)))
    val neighbors = HarSocialPolicy.neighbors(p.observation, p.replies)
    val witnessed = HarRuntimeFrame.observedOtherArrests(config, p.observation, p.replies,
      Option.when(config.otherArrestPerception)(port.selfRef), p.missions)
    val previous = port.civil.harState.get
    HarCore.step(previous, frame) match {
      case Left(reason) => suspend(reason.toString)
      case Right(next) =>
        port.updateCivil(port.civil.copy(harState = Some(next), harRuntime = s.copy(
          pending = None, phase = HarRuntimePhase.Running, flockNeighbors = neighbors, attackCandidates = (if (config.attack.nonEmpty) HarAttackPolicy.candidates(p.observation, p.replies) else Vector.empty), nextTick = Some(Math.addExact(port.tick, 1)))))
        port.report(Map("tick" -> port.tick, "as_of_tick" -> frame.tick, "previous_mode" -> previous.mode.toString,
          "mode" -> next.mode.toString, "intention" -> next.evaluation.get.intention.toString, "energy" -> next.energy,
          "arrest_probability" -> frame.arrestProbability, "police" -> frame.metPolice.size,
          "events" -> frame.events.map(_.kind.toString), "police_liking" -> next.evaluation.get.policeLiking,
          "arrest_other_around" -> frame.arrestOtherAround,
          "other_arrest_targets" -> witnessed.map(_.target.id), "other_arrest_workers" -> witnessed.map(_.worker.id),
          "surrounded" -> surround.surrounded, "blocked_directions" -> surround.blocked.map(_.direction.toString),
          "cardinal_obstacles" -> surround.blocked.map(b => Map("direction" -> b.direction.toString,
            "obstacle" -> b.obstacle.toString, "officers" -> b.officers.map(_.id))),
          "contagion_signals" -> frame.perceivedEmotions.size, "emotions" -> next.emotions.map(_.kind.toString),
          "flock_neighbors" -> neighbors.size, "completed_action" -> "None"), "har_runtime_step")
    }
  }
}
