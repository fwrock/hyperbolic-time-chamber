package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

final class HarTeamHandler(stateFn: () => PoliceTeamState, setFn: PoliceTeamState => Unit,
  selfFn: () => CivilEntityRef, tickFn: () => Long,
  requestFn: (AnyRef, String) => Unit, sendFn: (CivilEntityRef, AnyRef) => Unit,
  spawnFn: (Long, ArrestTeamState) => Unit, finishFn: Option[Long] => Unit,
  reportFn: (Map[String, Any], String) => Unit,
  nativeBeginFn: () => Boolean = () => false) {
  private def issueOrders(): Unit = {
    val s = stateFn(); val tick = tickFn()
    if (s.physicalOrders && s.registered && !s.closing && tick < s.endTick) s.members.foreach { member =>
      val mission = s.missions.find(m => m.claim.members.exists(_.officer.key == member.officer.key) &&
        m.activeMembers.forall(_.exists(_.key == member.officer.key)))
      val target = mission.flatMap { m =>
        val views = s.observations.filter(o => o.fromTick <= tick - 1 && tick - 1 <= o.untilTick)
          .groupBy(_.officer.key).valuesIterator.map(_.maxBy(_.fromTick)).toVector
        HarTeamPolicy.targets(views).filter(t => s.trackModeChanges || t.mode == org.interscity.htc.model.civil.behavior.har.HarMode.Violent).find(_.target.key == m.claim.target.target.key)
      }
      sendFn(member.officer, HarOfficerOrder(tick, mission.map(_.claim.generation).getOrElse(0L),
        target.map(_.position).getOrElse(member.formation), if (target.nonEmpty) s.captureRangeMeters else 0,
        member.formation, s.maxFormationDeviationMeters, mission.map(m => HarCaptureAssignment(
          m.claim.worker, m.claim.generation, m.claim.target.target))))
    }
  }
  def onTick(): Unit = {
    val s = stateFn(); val tick = tickFn()
    if (s.nativePerception && s.lastDecisionTick == tick) {
      finishFn(Option.when(tick < s.endTick)(Math.addExact(tick, 1))); return
    }
    if (s.nativePerception && s.registered && tick < s.endTick && s.pending.isEmpty && s.pendingBirth.isEmpty && nativeBeginFn()) return
    if (s.nativePerception) setFn(stateFn().copy(lastDecisionTick = tick))
    issueOrders()
    if (tick >= s.endTick) {
      if (!s.closing) {
        setFn(s.copy(closing = true))
        s.missions.foreach(m => sendFn(m.claim.worker, HarCancelCapture(m.claim.generation)))
      }
      finishFn(None)
    } else if (s.pending.nonEmpty || s.pendingBirth.nonEmpty) ()
    else if (!s.registered) {
      setFn(s.copy(pending = Some(HarTeamPending(None))))
      requestFn(HarRegisterTeam(s.members.map(_.officer)), "har-register")
    } else if (s.sequence >= s.maxCaptureActors) finishFn(Some(if (s.physicalOrders) Math.addExact(tick, 1) else s.endTick))
    else HarTeamPolicy.select(s, tick) match {
      case None => finishFn(Some(Math.addExact(tick, 1)))
      case Some((target, members)) =>
        val generation = Math.addExact(s.sequence, 1)
        val id = Math.addExact(s.captureActorIdBase, generation)
        val claim = HarCaptureClaim(selfFn(), CivilEntityRef(id, CivilActorClasses.ArrestTeam), generation, target, members)
        setFn(s.copy(sequence = generation, pending = Some(HarTeamPending(Some(claim)))))
        requestFn(HarClaimTarget(claim), "har-claim")
    }
  }
  def registered(reply: HarRegistryReply): Unit = {
    val s = stateFn()
    setFn(s.copy(pending = None, registered = reply.status == HarRegistryStatus.Granted))
    issueOrders()
    reportFn(Map("tick" -> tickFn(), "status" -> reply.status.toString), "har_team_registered")
    finishFn(if (reply.status == HarRegistryStatus.Granted) Some(Math.addExact(tickFn(), 1)) else None)
  }
  def claimed(reply: HarRegistryReply): Unit = {
    val s = stateFn(); val claim = s.pending.get.claim.get
    setFn(s.copy(pending = None))
    if (reply.status == HarRegistryStatus.Granted) {
      if (tickFn() + 1 >= s.endTick) { sendFn(CivilEntityRef(s.registry.id, CivilActorClasses.Environment, s.registry.actorType), HarReleaseTarget(claim)); finishFn(None) }
      else {
        setFn(stateFn().copy(missions = s.missions :+ HarTeamMission(claim), pendingBirth = Some(claim.worker.id)))
        spawnFn(claim.worker.id, ArrestTeamState(Math.addExact(tickFn(), 1), endTick = s.endTick, registry = s.registry,
          claim = claim, captureRangeMeters = s.captureRangeMeters, maxFormationDeviationMeters = s.maxFormationDeviationMeters,
          contributionPerCycle = s.contributionPerCycle, confirmCaptures = s.confirmCaptures, trackModeChanges = s.trackModeChanges))
        reportFn(Map("tick" -> tickFn(), "generation" -> claim.generation, "target_id" -> claim.target.target.id,
          "worker_id" -> claim.worker.id, "members" -> claim.members.map(_.officer.id)), "har_team_dispatched")
      }
    } else finishFn(Some(Math.addExact(tickFn(), 1)))
  }
  def born(id: Long): Unit = if (stateFn().pendingBirth.contains(id)) {
    setFn(stateFn().copy(pendingBirth = None)); finishFn(Some(Math.addExact(tickFn(), 1)))
  }
  def observed(source: CivilEntityRef, observation: HarOfficerObservation): Boolean = {
    val s = stateFn()
    if (s.nativePerception || source.key != observation.officer.key || !s.members.exists(_.officer.key == source.key) || observation.fromTick > tickFn()) false
    else {
      val previous = s.observations.filter(_.officer.key == source.key)
      if (previous.exists(_.fromTick > observation.fromTick) || previous.exists(o => o.fromTick == observation.fromTick && o != observation)) false
      else {
        val history = (observation +: previous.filterNot(_.fromTick == observation.fromTick)).sortBy(-_.fromTick).take(2)
        setFn(s.copy(observations = (s.observations.filterNot(_.officer.key == source.key) ++ history)
          .sortBy(o => (o.officer.key, -o.fromTick))))
        true
      }
    }
  }
  def ready(source: CivilEntityRef, generation: Long): Unit = {
    val s = stateFn()
    s.missions.find(m => m.claim.worker.key == source.key && m.claim.generation == generation && !m.ready).foreach { mission =>
      setFn(s.copy(missions = s.missions.map(m => if (m == mission) m.copy(ready = true) else m)))
      reportFn(Map("tick" -> tickFn(), "generation" -> generation, "target_id" -> mission.claim.target.target.id), "har_capture_proposed")
    }
  }
  def physicalObserved(source: CivilEntityRef, sample: HarOfficerPhysicalSample): Boolean = {
    val s = stateFn()
    if (!s.physicalOrders || source.key != sample.officer.key || sample.tick != tickFn() ||
        !s.members.exists(_.officer.key == source.key)) false
    else {
      val previous = s.physicalSamples.filter(_.officer.key == source.key)
      if (previous.exists(p => p.tick > sample.tick || (p.tick == sample.tick && p != sample))) false
      else {
        val history = (sample +: previous.filterNot(_.tick == sample.tick)).sortBy(-_.tick).take(2)
        setFn(s.copy(physicalSamples = s.physicalSamples.filterNot(_.officer.key == source.key) ++ history))
        true
      }
    }
  }
  def membersChanged(source: CivilEntityRef, generation: Long, raw: Vector[CivilEntityRef]): Unit = {
    val s = stateFn(); val members = raw.map(HarTeamInterning.ref)
    s.missions.find(m => m.claim.worker.key == source.key && m.claim.generation == generation).foreach { mission =>
      val old = mission.activeMembers.getOrElse(mission.claim.members.map(_.officer))
      if (members.size <= old.size && members.map(_.key).distinct.size == members.size &&
          members.forall(r => old.exists(_.key == r.key))) {
        val removed = old.filterNot(r => members.exists(_.key == r.key))
        setFn(s.copy(missions = s.missions.map(m => if (m == mission) m.copy(activeMembers = Some(members)) else m)))
        removed.foreach(r => sendFn(r, HarOfficerMissionEnded(mission.claim.worker, generation)))
      }
    }
  }
  def closed(source: CivilEntityRef, generation: Long): Unit = {
    val s = stateFn()
    s.missions.filter(m => m.claim.worker.key == source.key && m.claim.generation == generation).foreach { mission =>
      mission.claim.members.foreach(m => sendFn(m.officer, HarOfficerMissionEnded(mission.claim.worker, generation)))
    }
    setFn(s.copy(missions = s.missions.filterNot(m => m.claim.worker.key == source.key && m.claim.generation == generation)))
  }
}
