package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

final class HarTeamPerceptionHandler(stateFn: () => PoliceTeamState, setFn: PoliceTeamState => Unit,
  tickFn: () => Long, requestFn: (CivilEntityRef, HarObserveOfficer) => Unit,
  replyFn: (CivilEntityRef, HarCaptureSampleReply) => Unit, completeFn: () => Unit,
  reportFn: (Map[String, Any], String) => Unit) {
  def begin(): Boolean = {
    val s = stateFn(); val at = tickFn() - 1
    if (s.nativeAsOfTick == at && s.nativeRound.isEmpty) false
    else {
      if (s.nativeRound.isEmpty) {
        setFn(s.copy(nativeRound = Some(HarTeamObservationRound(at)), observations = Vector.empty))
        s.members.foreach(m => requestFn(m.officer, HarObserveOfficer(at)))
      }
      true
    }
  }
  def observed(source: CivilEntityRef, reply: HarOfficerObservationReply): Unit = {
    val s = stateFn(); val round = s.nativeRound.get
    var observations = s.observations
    var physical = s.physicalSamples
    reply.observation.filter(o => reply.status == HarSampleStatus.Complete && o.officer.key == source.key &&
      o.fromTick == round.asOfTick && o.untilTick == round.asOfTick).foreach { o =>
      val old = physical.find(p => p.officer.key == source.key && p.tick == round.asOfTick)
      if (old.forall(_.position == o.position)) {
        observations :+= HarTeamInterning.observation(o)
        val history = (HarOfficerPhysicalSample(source, round.asOfTick, o.position) +:
          physical.filter(p => p.officer.key == source.key && p.tick != round.asOfTick)).sortBy(-_.tick).take(2)
        physical = physical.filterNot(_.officer.key == source.key) ++ history
      }
    }
    val next = round.copy(received = round.received :+ source.key)
    setFn(s.copy(nativeRound = Some(next), observations = observations, physicalSamples = physical))
    if (next.received.size == s.members.size) {
      val complete = stateFn().copy(nativeRound = None, nativeAsOfTick = round.asOfTick, deferredSamples = Vector.empty)
      val deferred = stateFn().deferredSamples
      setFn(complete)
      deferred.foreach(r => replyFn(r.worker, sample(r.worker, r.request, r.requestSeq)))
      reportFn(Map("tick" -> tickFn(), "as_of_tick" -> round.asOfTick,
        "available_officers" -> observations.size, "officers" -> s.members.size), "har_native_team_observation")
      completeFn()
    }
  }
  private def sample(source: CivilEntityRef, request: HarCaptureSampleRequest, seq: Long): HarCaptureSampleReply = {
    val s = stateFn()
    s.missions.find(m => m.claim.worker.key == source.key && m.claim.generation == request.generation)
      .filter(_ => !s.closing && tickFn() < s.endTick)
      .map(m => HarTeamPolicy.sample(s, m.claim, request.asOfTick, seq))
      .getOrElse(HarCaptureSampleReply(seq, request.generation, request.asOfTick, HarSampleStatus.Invalid))
  }
  /** Returns true when it has answered or retained the request's reply obligation. */
  def requested(source: CivilEntityRef, request: HarCaptureSampleRequest, seq: Long): Boolean = {
    val s = stateFn()
    if (!s.nativePerception) return false
    val valid = request.asOfTick == tickFn() - 1 && s.registered && !s.closing && tickFn() < s.endTick &&
      s.missions.exists(m => m.claim.worker.key == source.key && m.claim.generation == request.generation)
    if (!valid) {
      replyFn(source, HarCaptureSampleReply(seq, request.generation, request.asOfTick, HarSampleStatus.Invalid)); true
    } else if (s.nativeAsOfTick == request.asOfTick && s.nativeRound.isEmpty) false
    else if (s.pending.nonEmpty || s.pendingBirth.nonEmpty || s.deferredSamples.size >= s.members.size * 8) {
      replyFn(source, HarCaptureSampleReply(seq, request.generation, request.asOfTick, HarSampleStatus.Unavailable)); true
    } else {
      val route = HarTeamSampleRoute(source, request, seq)
      if (!s.deferredSamples.contains(route)) setFn(s.copy(deferredSamples = s.deferredSamples :+ route))
      begin()
      true
    }
  }
}
