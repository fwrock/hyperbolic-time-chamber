package org.interscity.htc
package model.hybrid.support.motorcycle

import core.types.Tick
import org.interscity.htc.model.hybrid.entity.event.data.link.LinkInfoData
import org.interscity.htc.model.hybrid.entity.state.MotorcycleState
import org.interscity.htc.model.hybrid.entity.state.enumeration.MovableStatusEnum.{ Finished, Moving, Parked }
import org.interscity.htc.model.hybrid.util.SpeedUtil.linkEntryDensitySpeed

class MotorcycleLinkHandler(
  reportFn:                (Map[String, Any], String) => Unit,
  entityIdFn:              () => String,
  currentTickFn:           () => Tick,
  journeyReporter:         MotorcycleJourneyReporter,
  onFinishSpontaneousFn:   Option[Tick] => Unit,
  onFinishPrivateVehicleFn: Long => Unit,
  selfDestructFn:          () => Unit,
  isPersonCentricFn:       () => Boolean,
  finishJourneyFn: (String, Long) => Unit,
  setMesoExitTickFn:       Option[Tick] => Unit,
  getTripDestinationFn: () => Option[Long],
  logDebugFn:              String => Unit,
  // Defaulted to conservative-mode-safe no-ops so existing/other in-flight callers that predate
  // this Time Warp wiring keep compiling unchanged -- same pattern as CarSignalHandler/CarLinkHandler.
  isTimeWarpFn: () => Boolean = () => false,
  isAwaitingReplyFn: (String, String, Long) => Boolean = (_, _, _) => false,
  consumeAwaitedReplyFn: String => Unit = _ => ()
) {

  private def enterLinkAwaitKey(linkId: Long): String = model.hybrid.actor.Movable.enterLinkAwaitKey(linkId)
  private def leaveLinkAwaitKey(linkId: Long): String = model.hybrid.actor.Movable.leaveLinkAwaitKey(linkId)

  def handleEnterLink(linkId: Long, data: LinkInfoData, state: MotorcycleState): Unit = {
    consumeAwaitedReplyFn(enterLinkAwaitKey(linkId))
    val baseSpeed       = linkEntryDensitySpeed(
      length        = data.linkLength,
      capacity      = data.linkCapacity,
      numberOfCars  = data.linkNumberOfCars,
      freeSpeed     = data.linkFreeSpeed,
      lanes         = data.linkLanes
    )
    val motorcycleSpeed = baseSpeed * 1.2
    val motorcycleSpeedMs = motorcycleSpeed / 3.6
    val time            = data.linkLength / motorcycleSpeedMs

    state.mesoBoundarySpeedMps = motorcycleSpeedMs
    state.status = Moving
    journeyReporter.sumoIdealTravelTimeSeconds +=
      data.linkLength / (math.max(0.1, data.linkFreeSpeed) / 3.6)
    journeyReporter.updateHaltingState(motorcycleSpeed, 0.0)
    if (journeyReporter.sumoDepartTick.isEmpty) {
      journeyReporter.sumoDepartTick  = Some(currentTickFn())
      journeyReporter.sumoDepartSpeed = motorcycleSpeed
      journeyReporter.sumoDepartLane  = Some(s"${linkId}_0")
      journeyReporter.sumoDepartPos   = 0.0
    }
    reportFn(
      Map(
        "event_type"      -> "enter_link",
        "motorcycle_id"   -> entityIdFn(),
        "link_id"         -> linkId,
        "mode"            -> "MESO",
        "link_length"     -> data.linkLength,
        "travel_time"     -> time,
        "speed"           -> motorcycleSpeed,
        "speed_multiplier" -> 1.2,
        "tick"            -> currentTickFn()
      ),
      "enter_link"
    )
    val exitTick = model.hybrid.support.car.MesoLinkTiming.exitTick(currentTickFn(), time, originAtEnd = false, carry = model.hybrid.util.VehicleSimulationConfig.mesoCarryRounding, state)
    setMesoExitTickFn(Some(exitTick))
    onFinishSpontaneousFn(Some(exitTick))
  }

  def handleLeaveLink(linkId: Long, data: LinkInfoData, state: MotorcycleState): Unit = {
    val awaitKey = leaveLinkAwaitKey(linkId)
    val isStale =
      if (isTimeWarpFn())
        !isAwaitingReplyFn(awaitKey, "LeaveLinkData", data.requestSeq)
      else
        state.status == Parked || state.status == Finished
    if (isStale) {
      logDebugFn(
        s"${entityIdFn()}: Discarding stale ReceiveLeaveLinkInfo for link $linkId " +
          s"(status=${state.status}, trip already finalized)."
      )
      return
    }
    consumeAwaitedReplyFn(awaitKey)
    state.distance += data.linkLength
    journeyReporter.sumoArrivalSpeed = state.mesoBoundarySpeedMps
    journeyReporter.sumoArrivalLane  = Some(s"${linkId}_0")
    journeyReporter.sumoArrivalPos   = data.linkLength
    journeyReporter.updateHaltingState(0.0, 0.0)
    setMesoExitTickFn(None)
    reportFn(
      Map(
        "event_type"     -> "leave_link",
        "motorcycle_id"  -> entityIdFn(),
        "link_id"        -> linkId,
        "mode"           -> "MESO",
        "total_distance" -> state.distance,
        "tick"           -> currentTickFn()
      ),
      "leave_link"
    )
    val routeDepleted =
      state.currentPath.isEmpty && state.bestRoute.forall(_.isEmpty)
    if (routeDepleted && state.status != Finished) {
      val tripDest = getTripDestinationFn().getOrElse(state.destination)
      finishJourneyFn("reached_destination", tripDest)
      onFinishPrivateVehicleFn(tripDest)
      onFinishSpontaneousFn(None)
      if (!isPersonCentricFn()) selfDestructFn()
    } else {
      onFinishSpontaneousFn(Some(if (model.hybrid.util.VehicleSimulationConfig.mesoImmediateNodeTransfer) currentTickFn() else currentTickFn() + 1))
    }
  }
}
