package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.SpatialObservation
import org.interscity.htc.model.civil.support.HarAttackCandidate

final case class HarRuntimeConfig(arrestScale: Double, riskFormula: EpsteinRiskFormula,
  startTick: Long = 1, endTick: Long = 86400, individual: HarConfig = HarConfig(),
  initialMode: HarMode = HarMode.Peaceful, maxObservedCivilians: Int = 256,
  captureTeamPerception: Boolean = false, maxObservedPolice: Int = 256,
  retreat: Option[HarRetreatConfig] = None, surround: Option[HarSurroundConfig] = None, otherArrestPerception: Boolean = false,
  flocking: Option[HarFlockingConfig] = None, contagion: Option[HarContagionConfig] = None, attack: Option[HarAttackConfig] = None) {
  require((flocking.isEmpty && contagion.isEmpty && attack.isEmpty) || individual.maxSignals <= 256, "HAR social signal budget exceeds 256")
  require(arrestScale.isFinite && arrestScale > 0, "invalid HAR runtime arrest scale")
  require(startTick >= 1 && endTick > startTick && individual.stepSeconds == 1, "HAR runtime requires consecutive one-second cycles")
  require(maxObservedPolice > 0 && maxObservedPolice <= 256, "invalid HAR mission perception budget")
  require(maxObservedCivilians > 0 && maxObservedCivilians <= 256, "invalid HAR runtime perception budget")
}
enum HarRuntimePhase { case Waiting, Running, Suspended, Completed }
final case class HarRuntimePending(observation: SpatialObservation, civilians: Vector[CivilEntityRef],
  replies: Vector[HarCivilSignalReply] = Vector.empty,
  police: Vector[CivilEntityRef] = Vector.empty, missions: Vector[HarPoliceMissionReply] = Vector.empty)
final case class HarRuntimeDeferredCapture(source: CivilEntityRef, command: HarConfirmCapture, requestSeq: Long)
final case class HarRuntimeState(phase: HarRuntimePhase = HarRuntimePhase.Waiting,
  nextTick: Option[Long] = None, mobilityWakeTick: Option[Long] = None,
  lastWakeTick: Long = -1, pending: Option[HarRuntimePending] = None,
  failure: Option[String] = None, flockNeighbors: Vector[HarFlockNeighbor] = Vector.empty, attackCandidates: Vector[HarAttackCandidate] = Vector.empty, deferredCaptures: Vector[HarRuntimeDeferredCapture] = Vector.empty) {
  require(deferredCaptures.size <= 8, "HAR deferred capture budget exceeded")
}
