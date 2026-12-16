package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.core.util.str.StringPool
import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.spatial.geometry.Point2

final case class HarTeamMember(officer: CivilEntityRef, formation: Point2) {
  require(CivilActorClasses.isPolice(officer.classType), "HAR team member must be a police person")
}
final case class HarDetectedTarget(target: CivilEntityRef, position: Point2, mode: HarMode, resistance: Double) {
  require(CivilActorClasses.isCivilian(target.classType), "HAR target must be a civilian person")
  require(resistance.isFinite && resistance >= 0, "invalid HAR arrest resistance")
}
final case class HarOfficerObservation(officer: CivilEntityRef, fromTick: Long, untilTick: Long,
  position: Point2, targets: Vector[HarDetectedTarget] = Vector.empty) {
  require(fromTick >= -1 && untilTick >= fromTick, "invalid HAR observation validity")
  require(targets.size <= 256 && targets.map(_.target.key).distinct.size == targets.size, "invalid HAR detection budget or identity")
}
final case class HarCaptureClaim(team: CivilEntityRef, worker: CivilEntityRef, generation: Long,
  target: HarDetectedTarget, members: Vector[HarTeamMember])
final case class HarRegisteredTeam(team: CivilEntityRef, members: Vector[CivilEntityRef])
final case class HarClaimReceipt(claim: HarCaptureClaim, status: org.interscity.htc.model.civil.entity.event.HarRegistryStatus)
final case class HarTeamMission(claim: HarCaptureClaim, ready: Boolean = false, activeMembers: Option[Vector[CivilEntityRef]] = None)
final case class HarTeamPending(claim: Option[HarCaptureClaim])

final case class PoliceTeamState(startTick: Long = 0, scheduleOnTimeManager: Boolean = true,
  endTick: Long = 3600, registry: CivilEnvironmentRef, members: Vector[HarTeamMember],
  captureActorIdBase: Long, maxCaptureActors: Int = 10000, membersPerCapture: Int = 3,
  formationReserve: Int = 0, maxFormationDeviationMeters: Double = 10,
  captureRangeMeters: Double = 0.5, contributionPerCycle: Double = 1,
  observations: Vector[HarOfficerObservation] = Vector.empty, registered: Boolean = false,
  sequence: Long = 0, pending: Option[HarTeamPending] = None, missions: Vector[HarTeamMission] = Vector.empty,
  closing: Boolean = false, pendingBirth: Option[Long] = None,
  physicalOrders: Boolean = false, confirmCaptures: Boolean = false, trackModeChanges: Boolean = false,
  physicalSamples: Vector[org.interscity.htc.model.civil.entity.event.HarOfficerPhysicalSample] = Vector.empty,
  nativePerception: Boolean = false, nativeRound: Option[HarTeamObservationRound] = None, nativeAsOfTick: Long = -1,
  lastDecisionTick: Long = -1, deferredSamples: Vector[HarTeamSampleRoute] = Vector.empty)
  extends BaseState(startTick = startTick, scheduleOnTimeManager = scheduleOnTimeManager) {
  require(!nativePerception || physicalOrders, "native HAR perception requires physical officers")
  require(deferredSamples.size <= members.size * 8, "HAR sample reply budget exceeded")
  require(!confirmCaptures || physicalOrders, "HAR confirmation requires native physical officer samples")
  require(startTick >= 0 && endTick > startTick, "invalid HAR team window")
  require(members.nonEmpty && members.size <= 256 && members.map(_.officer.key).distinct.size == members.size, "invalid HAR roster")
  require(sequence >= 0 && sequence <= maxCaptureActors, "invalid HAR sequence")
  Math.addExact(captureActorIdBase, maxCaptureActors.toLong)
  require(captureActorIdBase >= 0 && maxCaptureActors > 0 && membersPerCapture > 0 && formationReserve >= 0,
    "invalid HAR dispatch parameters")
  require(membersPerCapture <= members.size && formationReserve <= members.size, "HAR dispatch exceeds roster")
  require(Vector(maxFormationDeviationMeters, captureRangeMeters, contributionPerCycle).forall(v => v.isFinite && v > 0), "invalid HAR coordination geometry or rate")
  require(observations.size <= members.size * 2 && observations.forall(o => members.exists(_.officer.key == o.officer.key)), "invalid HAR officer observations")
  require(physicalSamples.size <= members.size * 2 && physicalSamples.forall(o => members.exists(_.officer.key == o.officer.key)),
    "invalid HAR physical sample budget or membership")
}

enum HarCaptureStage { case Active, Ready, Closed }
final case class ArrestTeamState(startTick: Long, scheduleOnTimeManager: Boolean = true, endTick: Long,
  registry: CivilEnvironmentRef, claim: HarCaptureClaim, captureRangeMeters: Double = 0.5,
  maxFormationDeviationMeters: Double = 10, contributionPerCycle: Double = 1,
  progress: Double = 0, activeMembers: Vector[CivilEntityRef] = Vector.empty,
  initialized: Boolean = false, stage: HarCaptureStage = HarCaptureStage.Active,
  pendingSample: Boolean = false, lastSampleTick: Long = -1,
  confirmCaptures: Boolean = false, trackModeChanges: Boolean = false, pendingConfirmation: Boolean = false, cancelRequested: Boolean = false)
  extends BaseState(startTick = startTick, scheduleOnTimeManager = scheduleOnTimeManager) {
  require(endTick > startTick && claim.generation > 0 && claim.members.nonEmpty, "invalid HAR capture lifecycle")
  require(progress.isFinite && progress >= 0, "invalid HAR capture progress")
  require(Vector(captureRangeMeters, maxFormationDeviationMeters, contributionPerCycle).forall(v => v.isFinite && v > 0), "invalid HAR capture parameters")
}

object HarTeamInterning {
  def ref(r: CivilEntityRef): CivilEntityRef = r.copy(classType = StringPool.intern(org.interscity.htc.core.util.str.StringUtil.getModelClassNameWithoutPackage(
    org.interscity.htc.core.util.str.StringUtil.getModelClassName(r.classType))))
  def target(t: HarDetectedTarget): HarDetectedTarget = t.copy(target = ref(t.target))
  def member(m: HarTeamMember): HarTeamMember = m.copy(officer = ref(m.officer))
  def claim(c: HarCaptureClaim): HarCaptureClaim = c.copy(team = ref(c.team), worker = ref(c.worker), target = target(c.target), members = c.members.map(member))
  def observation(o: HarOfficerObservation): HarOfficerObservation = o.copy(officer = ref(o.officer), targets = o.targets.map(target))
}
