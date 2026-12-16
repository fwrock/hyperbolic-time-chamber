package org.interscity.htc.model.civil.entity.event

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.geometry.Point2

enum HarRegistryStatus { case Granted, Conflict, Invalid, Busy }
final case class HarRegisterTeam(members: Vector[CivilEntityRef]) extends BaseEventData
final case class HarClaimTarget(claim: HarCaptureClaim) extends BaseEventData
final case class HarRegistryReply(requestSeq: Long, generation: Long, status: HarRegistryStatus) extends BaseEventData
final case class HarReleaseTarget(claim: HarCaptureClaim) extends BaseEventData
final case class HarOfficerObserved(observation: HarOfficerObservation) extends BaseEventData
final case class HarCaptureSampleRequest(generation: Long, asOfTick: Long) extends BaseEventData
enum HarSampleStatus { case Complete, Unavailable, TargetLost, Invalid }
final case class HarCaptureSampleReply(requestSeq: Long, generation: Long, asOfTick: Long, status: HarSampleStatus,
  observations: Vector[HarOfficerObservation] = Vector.empty, target: Option[HarDetectedTarget] = None) extends BaseEventData
final case class HarCaptureReady(generation: Long, progress: Double) extends BaseEventData
final case class HarCaptureClosed(generation: Long, reason: String) extends BaseEventData
final case class HarCancelCapture(generation: Long) extends BaseEventData

final case class HarOfficerOrder(issuedTick: Long, generation: Long, destination: Point2,
  stopRangeMeters: Double, formation: Point2, maxFormationDeviationMeters: Double,
  capture: Option[HarCaptureAssignment] = None) extends BaseEventData {
  require(capture.forall(_.generation == generation), "HAR assignment differs from order generation")
  require(issuedTick >= 0 && generation >= 0, "invalid HAR physical order identity")
  require(stopRangeMeters.isFinite && stopRangeMeters >= 0 && maxFormationDeviationMeters.isFinite &&
    maxFormationDeviationMeters > 0, "invalid HAR physical order geometry")
}
final case class HarOfficerPhysicalSample(officer: CivilEntityRef, tick: Long, position: Point2) {
  require(tick >= 0, "invalid HAR physical sample tick")
}
final case class HarOfficerMotionObserved(sample: HarOfficerPhysicalSample) extends BaseEventData

final case class HarConfirmCapture(claim: HarCaptureClaim, position: Point2, asOfTick: Long,
  progress: Double, trackModeChanges: Boolean = false) extends BaseEventData {
  require(asOfTick >= 0 && progress.isFinite && progress > claim.target.resistance, "invalid HAR capture proof")
}
enum HarCaptureResult { case Captured, Disabled, Invalid, Busy, NotViolent, PositionChanged, ReleaseRejected, Stale }
final case class HarCaptureReply(requestSeq: Long, generation: Long, result: HarCaptureResult) extends BaseEventData
final case class HarAuthorizeCapture(claim: HarCaptureClaim) extends BaseEventData
final case class HarCommitCapture(claim: HarCaptureClaim) extends BaseEventData
final case class HarAbortCapture(claim: HarCaptureClaim) extends BaseEventData
final case class HarCaptureRegistryReply(requestSeq: Long, generation: Long, commit: Boolean,
  status: HarRegistryStatus) extends BaseEventData

final case class HarObserveOfficer(asOfTick: Long) extends BaseEventData
final case class HarOfficerObservationReply(requestSeq: Long, asOfTick: Long, status: HarSampleStatus,
  observation: Option[HarOfficerObservation] = None) extends BaseEventData
final case class HarObserveCivilSignal(asOfTick: Long) extends BaseEventData
enum HarCivilSignalStatus { case Complete, NotHar, Removed, Unavailable, Invalid }
final case class HarCivilSignalReply(requestSeq: Long, asOfTick: Long, civilian: CivilEntityRef,
  status: HarCivilSignalStatus, mode: Option[org.interscity.htc.model.civil.behavior.har.HarMode] = None,
  resistance: Option[Double] = None, social: Option[org.interscity.htc.model.civil.entity.state.HarSocialSignal] = None) extends BaseEventData

final case class HarOfficerMissionEnded(worker: CivilEntityRef, generation: Long) extends BaseEventData
final case class HarObservePoliceMission(asOfTick: Long) extends BaseEventData
final case class HarPoliceMissionReply(requestSeq: Long, asOfTick: Long, officer: CivilEntityRef,
  status: HarSampleStatus, capture: Option[HarCaptureAssignment] = None,
  previousPosition: Option[Point2] = None) extends BaseEventData

final case class HarCaptureMembersChanged(generation: Long, members: Vector[CivilEntityRef]) extends BaseEventData
