package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.geometry.Point2

object HarTeamPolicy {
  def observations(s: PoliceTeamState, members: Vector[HarTeamMember], at: Long): Option[Vector[HarOfficerObservation]] = {
    val selected = members.map(m => s.observations.filter(o => o.officer.key == m.officer.key && o.fromTick <= at && at <= o.untilTick)
      .maxByOption(_.fromTick))
    val values = selected.flatten
    if (!selected.forall(_.nonEmpty)) None
    else if (!s.physicalOrders) Some(values)
    else {
      val physical = members.map(m => s.physicalSamples.find(p => p.officer.key == m.officer.key && p.tick == at))
      Option.when(physical.forall(_.nonEmpty))(values.zip(physical.flatten).map { case (o, p) =>
        o.copy(fromTick = at, untilTick = at, position = p.position)
      })
    }
  }
  def targets(observations: Vector[HarOfficerObservation]): Vector[HarDetectedTarget] =
    observations.flatMap(_.targets).groupBy(_.target.key).valuesIterator
      .filter(_.distinct.size == 1).map(_.head).toVector.sortBy(_.target.key)

  def detected(observations: Vector[HarOfficerObservation]): Vector[HarDetectedTarget] =
    targets(observations).filter(_.mode == HarMode.Violent)

  def select(s: PoliceTeamState, tick: Long): Option[(HarDetectedTarget, Vector[HarTeamMember])] = {
    val assigned = s.missions.flatMap(_.claim.members.map(_.officer.key)).toSet
    val free = s.members.filterNot(m => assigned(m.officer.key))
    if (free.size < s.membersPerCapture + s.formationReserve) return None
    observations(s, s.members, tick - 1).flatMap { seen =>
      val positions = seen.map(o => o.officer.key -> o.position).toMap
      val eligible = free.filter(m => positions(m.officer.key).distance(m.formation) <= s.maxFormationDeviationMeters)
      val targets = detected(seen).filterNot(t => s.missions.exists(_.claim.target.target.key == t.target.key))
      if (eligible.size < s.membersPerCapture + s.formationReserve || targets.isEmpty) None
      else {
        val centre = Point2(seen.map(_.position.x).sum / seen.size, seen.map(_.position.y).sum / seen.size)
        val target = targets.minBy(t => (t.position.distance(centre), t.target.key))
        val members = eligible.sortBy(m => (positions(m.officer.key).distance(target.position), m.officer.key)).take(s.membersPerCapture)
        Some(target -> members)
      }
    }
  }
  def sample(s: PoliceTeamState, claim: HarCaptureClaim, at: Long, seq: Long): HarCaptureSampleReply = {
    def result(status: HarSampleStatus, values: Vector[HarOfficerObservation] = Vector.empty, target: Option[HarDetectedTarget] = None) =
      HarCaptureSampleReply(seq, claim.generation, at, status, values, target)
    val active = s.missions.find(m => m.claim.worker.key == claim.worker.key && m.claim.generation == claim.generation)
      .flatMap(_.activeMembers).map(_.map(_.key).toSet)
    val members = claim.members.filter(m => active.forall(_(m.officer.key)))
    observations(s, members, at) match {
      case None => result(HarSampleStatus.Unavailable)
      case Some(values) =>
        val views = values.flatMap(_.targets).filter(_.target.key == claim.target.target.key).distinct
        if (views.size > 1) result(HarSampleStatus.Unavailable)
        else views.headOption.filter(t => s.trackModeChanges || t.mode == HarMode.Violent) match {
          case None => result(HarSampleStatus.TargetLost)
          case Some(target) => result(HarSampleStatus.Complete, values, Some(target))
        }
    }
  }
  def progress(s: ArrestTeamState, sample: HarCaptureSampleReply): ArrestTeamState = {
    val expected = if (s.initialized) s.activeMembers.map(_.key).toSet else s.claim.members.map(_.officer.key).toSet
    val observed = sample.observations.map(_.officer.key).toSet
    if (s.stage != HarCaptureStage.Active || sample.generation != s.claim.generation || sample.asOfTick <= s.lastSampleTick ||
        sample.status != HarSampleStatus.Complete || sample.target.isEmpty ||
        sample.target.get.target.key != s.claim.target.target.key || (sample.target.get.mode != HarMode.Violent && !s.trackModeChanges) ||
        !expected.subsetOf(observed) || !observed.subsetOf(s.claim.members.map(_.officer.key).toSet) ||
        sample.observations.map(_.officer.key).distinct.size != sample.observations.size ||
        sample.observations.exists(o => o.fromTick > sample.asOfTick || o.untilTick < sample.asOfTick)) return s
    val positions = sample.observations.map(o => o.officer.key -> o.position).toMap
    val active = if (s.initialized) s.activeMembers.map(_.key).toSet else s.claim.members.map(_.officer.key).toSet
    val eligible = s.claim.members.filter(m => active(m.officer.key) && positions.get(m.officer.key)
      .exists(_.distance(m.formation) <= s.maxFormationDeviationMeters))
    val contributing = eligible.count(m => positions(m.officer.key).distance(sample.target.get.position) <= s.captureRangeMeters)
    val progress = s.progress + contributing * s.contributionPerCycle
    require(progress.isFinite, "HAR capture contribution overflow")
    s.copy(progress = progress, initialized = true, activeMembers = eligible.map(_.officer), lastSampleTick = sample.asOfTick,
      stage = if (progress > s.claim.target.resistance) HarCaptureStage.Ready else s.stage)
  }
}
