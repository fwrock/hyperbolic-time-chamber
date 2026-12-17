package org.interscity.htc.model.civil.entity.state

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.event.HarOfficerOrder
import org.interscity.htc.model.spatial.walking.SpatialActivityHold

final case class HarPoliceConfig(team: CivilEntityRef, speedMetersPerSecond: Double = 1,
  nativePerception: Boolean = false, maxObservedCivilians: Int = 256) {
  require(HarTeamInterning.ref(team).classType == CivilActorClasses.PoliceTeam, "invalid HAR commanding team")
  require(maxObservedCivilians > 0 && maxObservedCivilians <= 256, "invalid HAR observation budget")
  require(speedMetersPerSecond.isFinite && speedMetersPerSecond > 0, "invalid HAR police speed")
}
final case class HarPolicePendingMotion(order: HarOfficerOrder, hold: SpatialActivityHold, motionId: Long)
final case class HarPoliceMotionState(lastOrderTick: Long = -1, sequence: Long = 0,
  pending: Option[HarPolicePendingMotion] = None, queued: Option[HarOfficerOrder] = None,
  wakeSuspended: Boolean = false)
