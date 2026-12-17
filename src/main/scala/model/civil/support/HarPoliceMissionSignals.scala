package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

object HarPoliceMissionSignals {
  def record(s: PoliceState, capture: Option[HarCaptureAssignment], tick: Long): PoliceState = {
    val frame = HarPoliceMissionFrame(tick, capture.map(_.interned))
    s.harMissions.history.headOption match {
      case Some(old) if old.copy(fromTick = tick) == frame => s
      case Some(old) =>
        require(tick >= old.fromTick, "HAR police mission history went into the past")
        s.copy(harMissions = s.harMissions.copy(history = (frame +:
          s.harMissions.history.filterNot(_.fromTick == tick)).take(2)))
      case None => s.copy(harMissions = s.harMissions.copy(history = Vector(frame)))
    }
  }
  def initialize(s: PoliceState, tick: Long): PoliceState =
    if (s.harMissions.history.isEmpty) record(s, None, tick) else s
  def ended(s: PoliceState, rawSource: CivilEntityRef, command: HarOfficerMissionEnded, tick: Long): PoliceState = {
    val source = HarTeamInterning.ref(rawSource)
    if (s.config.har.exists(_.team.key == source.key) && s.harMissions.history.headOption.flatMap(_.capture)
        .exists(c => c.worker.key == HarTeamInterning.ref(command.worker).key && c.generation == command.generation))
      record(s, None, tick) else s
  }
  def reply(s: PoliceState, self: CivilEntityRef, source: CivilEntityRef, query: HarObservePoliceMission,
    seq: Long, tick: Long): HarPoliceMissionReply = {
    def result(status: HarSampleStatus, capture: Option[HarCaptureAssignment] = None) = {
      val previous = s.harPerception.positions.find(_.tick == query.asOfTick - 1).map(_.position)
      HarPoliceMissionReply(seq, query.asOfTick, self, status, capture, previous)
    }
    if (!CivilActorClasses.isCivilian(source.classType) || query.asOfTick < 0 || query.asOfTick != tick - 1)
      result(HarSampleStatus.Invalid)
    else if (s.config.har.isEmpty) result(HarSampleStatus.Complete)
    else s.harMissions.history.find(_.fromTick <= query.asOfTick) match {
      case None => result(HarSampleStatus.Unavailable)
      case Some(frame) =>
        val data = result(HarSampleStatus.Complete, frame.capture)
        if (frame.capture.exists(_.target.key != HarTeamInterning.ref(source).key) && data.previousPosition.isEmpty)
          result(HarSampleStatus.Unavailable)
        else data
    }
  }
}
