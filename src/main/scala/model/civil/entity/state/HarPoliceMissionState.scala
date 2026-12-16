package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.CivilActorClasses

final case class HarCaptureAssignment(worker: CivilEntityRef, generation: Long, target: CivilEntityRef) {
  require(HarTeamInterning.ref(worker).classType == CivilActorClasses.ArrestTeam && generation > 0 &&
    CivilActorClasses.isCivilian(target.classType), "invalid HAR capture assignment")
  def interned: HarCaptureAssignment = copy(worker = HarTeamInterning.ref(worker), target = HarTeamInterning.ref(target))
}
final case class HarPoliceMissionFrame(fromTick: Long, capture: Option[HarCaptureAssignment] = None)
final case class HarPoliceMissionState(history: Vector[HarPoliceMissionFrame] = Vector.empty, planEnded: Boolean = false)
