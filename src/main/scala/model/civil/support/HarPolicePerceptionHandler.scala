package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2

trait HarPolicePerceptionPort {
  def police: PoliceState
  def updatePolice(s: PoliceState): Unit
  def tick: Long
  def selfRef: CivilEntityRef
  def vision: Option[SpatialVisionConfig]
  def origin: Option[Point2]
  def topology: SpatialTopology
  def queryDomain(query: SpatialDomainObservationRequest, domain: SpatialDomainRef): Unit
  def queryCivilian(target: CivilEntityRef, query: HarObserveCivilSignal): Unit
  def reply(team: CivilEntityRef, reply: HarOfficerObservationReply): Unit
  def report(data: Map[String, Any], label: String): Unit
}

final class HarPolicePerceptionHandler(port: HarPolicePerceptionPort) {
  private def set(s: HarPolicePerceptionState): Unit = port.updatePolice(port.police.copy(harPerception = s))
  def position(sample: HarOfficerPhysicalSample): Unit = {
    val s = port.police.harPerception
    val positions = (sample +: s.positions.filterNot(_.tick == sample.tick)).sortBy(-_.tick).take(3)
    set(s.copy(positions = positions))
  }
  def requested(rawSource: CivilEntityRef, query: HarObserveOfficer, seq: Long): Unit = {
    val source = HarTeamInterning.ref(rawSource)
    def reject(status: HarSampleStatus): Unit = port.reply(source, HarOfficerObservationReply(seq, query.asOfTick, status))
    val c = port.police.config.har
    val s = port.police.harPerception
    if (!c.exists(h => h.nativePerception && h.team.key == source.key) || query.asOfTick != port.tick - 1 || query.asOfTick < 0) {
      reject(HarSampleStatus.Invalid); return
    }
    if (s.pending.nonEmpty || port.vision.isEmpty) { reject(HarSampleStatus.Unavailable); return }
    val origin = s.positions.find(_.tick == query.asOfTick).map(_.position).orElse(port.origin)
    if (origin.isEmpty) { reject(HarSampleStatus.Unavailable); return }
    val id = Math.addExact(s.sequence, 1)
    val observer = SpatialEntityRef(org.interscity.htc.core.util.str.StringUtil.getModelClassName(port.selfRef.classType), port.selfRef.id)
    SpatialPerception.prepare(id, port.tick, observer, origin.get, port.vision.get, port.topology) match {
      case Left(_) => set(s.copy(sequence = id)); reject(HarSampleStatus.Unavailable)
      case Right(pending) =>
        set(s.copy(sequence = id, pending = Some(HarPolicePerceptionPending(source, seq, pending))))
        pending.domains.foreach(d => port.queryDomain(SpatialDomainObservationRequest(id, pending.asOfTick,
          observer, pending.origin, pending.config.rangeMeters, pending.config.maxEntities,
          pending.config.topology.topologySha256), d))
    }
  }
  private def finish(status: HarSampleStatus, targets: Vector[HarDetectedTarget] = Vector.empty): Unit = {
    val s = port.police.harPerception; val p = s.pending.get
    val observation = Option.when(status == HarSampleStatus.Complete)(HarOfficerObservation(port.selfRef,
      p.spatial.asOfTick, p.spatial.asOfTick, p.spatial.origin, targets.sortBy(_.target.key)))
    set(s.copy(pending = None))
    port.reply(p.team, HarOfficerObservationReply(p.requestSeq, p.spatial.asOfTick, status, observation))
    port.report(Map("tick" -> port.tick, "as_of_tick" -> p.spatial.asOfTick, "status" -> status.toString,
      "targets" -> targets.map(_.target.id)), "har_native_officer_observation")
  }
  def domainReplied(reply: SpatialDomainObservationReply): Unit = {
    val s = port.police.harPerception; val p = s.pending.get
    val bounded = if (p.spatial.replies.map(_.placements.size).sum.toLong + reply.placements.size > p.spatial.config.maxEntities)
      reply.copy(status = SpatialObservationStatus.BudgetExceeded, placements = Vector.empty) else reply
    val next = p.spatial.copy(replies = p.spatial.replies :+ bounded)
    set(s.copy(pending = Some(p.copy(spatial = next))))
    if (next.replies.size == next.domains.size) {
      val seen = SpatialPerception.finish(next, port.topology)
      val targets = seen.visible.filter(p => CivilActorClasses.isCivilian(p.entity.classType))
      if (seen.status != SpatialObservationStatus.Complete || targets.size > port.police.config.har.get.maxObservedCivilians)
        finish(HarSampleStatus.Unavailable)
      else if (targets.isEmpty) finish(HarSampleStatus.Complete)
      else {
        set(port.police.harPerception.copy(pending = Some(port.police.harPerception.pending.get.copy(
          visible = targets, queryingCivilians = true))))
        targets.foreach(p => port.queryCivilian(HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)),
          HarObserveCivilSignal(next.asOfTick)))
      }
    }
  }
  def civilianReplied(raw: HarCivilSignalReply): Unit = {
    val reply = raw.copy(civilian = HarTeamInterning.ref(raw.civilian))
    val s = port.police.harPerception; val p = s.pending.get
    val replies = p.signals :+ reply
    set(s.copy(pending = Some(p.copy(signals = replies))))
    if (replies.size == p.visible.size) {
      val invalid = replies.exists(r => r.status == HarCivilSignalStatus.Unavailable || r.status == HarCivilSignalStatus.Invalid ||
        (r.status == HarCivilSignalStatus.Complete && (r.mode.isEmpty || r.resistance.forall(v => !v.isFinite || v < 0))))
      if (invalid) finish(HarSampleStatus.Unavailable)
      else {
        val positions = p.visible.map(v => HarTeamInterning.ref(CivilEntityRef(v.entity.id, v.entity.classType)).key -> v.footprint.pose.position).toMap
        finish(HarSampleStatus.Complete, replies.filter(_.status == HarCivilSignalStatus.Complete).map(r =>
          HarDetectedTarget(r.civilian, positions(r.civilian.key), r.mode.get, r.resistance.get)))
      }
    }
  }
}
