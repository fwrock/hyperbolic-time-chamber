package org.interscity.htc
package model.mobility.support.car

import core.types.Tick
import org.interscity.htc.model.mobility.entity.event.data.link.LinkInfoData
import org.interscity.htc.model.mobility.entity.state.CarState
import org.interscity.htc.model.mobility.entity.state.enumeration.MovableStatusEnum.{Finished, Moving, Parked}
import org.interscity.htc.model.mobility.util.SpeedUtil.linkEntryDensitySpeed

/** Handles MESO link enter/leave events for Car actors.
  *
  * Responsibilities:
  *   - actHandleReceiveEnterLinkInfo: speed calculation, SUMO depart tracking
  *   - actHandleReceiveLeaveLinkInfo: distance accumulation, halting state, route completion
  */
class CarLinkHandler(
  private val reportFn: (Map[String, Any], String) => Unit,
  private val entityIdFn: () => String,
  private val currentTickFn: () => Tick,
  private val journeyReporter: CarJourneyReporter,
  private val onFinishSpontaneousFn: Option[Tick] => Unit,
  private val finishAndCleanupFn: (String, Long) => Unit,
  private val logStaleEventDebugFn: String => Unit,
  private val setCurrentLinkIdFn: Option[Long] => Unit,
  private val setCurrentLinkLengthFn: Double => Unit,
  private val setLinkEntryTickFn: Option[Tick] => Unit,
  private val getLinkEntryTickFn: () => Option[Tick],
  private val setMesoExitTickFn: Option[Tick] => Unit,
  private val getTripDestinationFn: () => Option[Long],
  // Defaulted to conservative-mode-safe no-ops so existing/other in-flight callers that predate
  // this Time Warp wiring keep compiling unchanged; Car.scala's real construction site passes all
  // three explicitly -- same pattern as CarSignalHandler.
  private val isTimeWarpFn: () => Boolean = () => false,
  private val isAwaitingReplyFn: (String, String, Long) => Boolean = (_, _, _) => false,
  private val consumeAwaitedReplyFn: String => Unit = _ => (),
  private val disruptionBoundaryFn: () => Boolean = () => false,
  private val onEntryAcceptedFn: () => Unit = () => ()
) {

  private def enterLinkAwaitKey(linkId: Long): String = model.mobility.actor.Movable.enterLinkAwaitKey(linkId)
  private def leaveLinkAwaitKey(linkId: Long): String = model.mobility.actor.Movable.leaveLinkAwaitKey(linkId)

  def handleEnterLink(linkId: Long, data: LinkInfoData, state: CarState): Unit = {
    val tick     = if (data.entryTick >= 0L) data.entryTick else currentTickFn()
    val entityId = entityIdFn()

    // EnterLinkData -> ReceiveEnterLinkInfo is a single-shot, terminal reply (confirmed against
    // LinkVehicleFlowHandler.handleEnterLinkMeso -- unlike Node's capacity-Full case, the Link
    // never sends a second, later reply for the same request) -- but "single-shot" only means the
    // Link never sends a SECOND reply to the SAME request; it does NOT mean this specific delivery
    // can't be a reply to an OLDER, since-superseded request (e.g. Car re-sent EnterLinkData after
    // an unrelated Time Warp rollback). Same rollback-immune staleness gate as handleLeaveLink
    // below, added 2026-09-11 after a real run showed this exact reply dominating rollback volume
    // (docs/KNOWN_GAPS.md's Cause 3) -- Movable.isKnownSupersededReply now also short-circuits most
    // of these before they even reach here, but a defensive check at the point that actually
    // applies this data to `state` costs little and stays correct even if that upstream check ever
    // has a gap.
    val awaitKey = enterLinkAwaitKey(linkId)
    val isStale =
      if (isTimeWarpFn())
        !isAwaitingReplyFn(awaitKey, "EnterLinkData", data.requestSeq)
      else
        state.status == Parked || state.status == Finished
    if (isStale) {
      logStaleEventDebugFn(
        s"$entityId: Discarding stale ReceiveEnterLinkInfo for link $linkId " +
          s"(status=${state.status}, request already superseded)."
      )
      return
    }
    consumeAwaitedReplyFn(awaitKey)
    onEntryAcceptedFn()
    state.pendingEntryOffer = None
    state.entryReconsiderTick = None
    state.disruptionControlled = data.disruptionControlled
    state.disruptionTimingTick = Long.MinValue
    state.journey.reservedAdmissionLink = None
    state.journey.leaveAckRequired = data.leaveAckRequired

    if (journeyReporter.sumoDepartTick.nonEmpty && data.mesoEntryWaitSeconds > 0)
      journeyReporter.updateHaltingState(0.0,data.mesoEntryWaitSeconds)
    setCurrentLinkIdFn(Some(linkId))
    setCurrentLinkLengthFn(data.linkLength)
    setLinkEntryTickFn(Some(tick))

    state.journey.mesoOriginActive = data.mesoOriginAtEnd
    val speed = if (data.mesoOriginAtEnd) 0.0 else linkEntryDensitySpeed(
      length       = data.linkLength,
      capacity     = data.linkCapacity,
      numberOfCars = data.linkNumberOfCars,
      freeSpeed    = data.linkFreeSpeed,
      lanes        = data.linkLanes
    )

    val speedMs = speed / 3.6
    state.journey.mesoBoundarySpeedMps = speedMs
    state.journey.boundaryRemainderSeconds = 0.0
    state.journey.boundaryExitTick = None
    state.journey.lastMicroLane = None
    val time = if (data.mesoOriginAtEnd) 1.0 else data.linkLength / speedMs
    state.status = Moving
    journeyReporter.sumoIdealTravelTimeSeconds += data.linkLength / (math.max(0.1, data.linkFreeSpeed) / 3.6)

    if (journeyReporter.sumoDepartTick.isEmpty) {
      journeyReporter.sumoDepartTick  = Some(tick)
      journeyReporter.sumoDepartSpeed = speed
      journeyReporter.sumoDepartLane  = Some(s"${linkId}_0")
      journeyReporter.sumoDepartPos   = 0.0

    }

    reportFn(
      Map(
        "event_type"      -> (if (data.mesoOriginAtEnd) "meso_origin_admitted" else "enter_link"),
        "car_id"          -> entityId,
        "link_id"         -> linkId,
        "mode"            -> "MESO",
        "link_length"     -> data.linkLength,
        "link_capacity"   -> data.linkCapacity,
        "cars_in_link"    -> data.linkNumberOfCars,
        "free_speed"      -> data.linkFreeSpeed,
        "calculated_speed" -> speed,
        "travel_time"     -> time,
        "admission_wait_seconds" -> data.mesoEntryWaitSeconds,
        "lanes"           -> data.linkLanes,
        "tick"            -> tick
      ),
      if (data.mesoOriginAtEnd) "meso_origin_admitted" else "enter_link"
    )

    val exitTick = mesoExitTick(tick, time, data.mesoOriginAtEnd, state)
    setMesoExitTickFn(Some(exitTick))
    if (data.entryTick >= 0L && exitTick <= currentTickFn()) ()
    else if (data.delegatedExitTick < 0L) onFinishSpontaneousFn(Some(exitTick))
    else if (data.delegatedExitTick != exitTick)
      logStaleEventDebugFn(
        s"$entityId: link $linkId scheduled this car's wake at ${data.delegatedExitTick} but it computed $exitTick")
  }

  private def mesoExitTick(tick: Tick, timeSeconds: Double, originAtEnd: Boolean, state: CarState): Tick =
    MesoLinkTiming.exitTick(tick, timeSeconds / math.max(1e-9, state.journey.secondsPerTick), originAtEnd,
      !state.disruptionControlled && model.mobility.util.VehicleSimulationConfig.mesoCarryRounding, state.journey)

  def handleLeaveLink(linkId: Long, data: LinkInfoData, state: CarState): Unit = {
    val tick     = currentTickFn()
    val entityId = entityIdFn()

    // Guard: discard stale callbacks for already-finalised trips. Under Time Warp, a rollback can
    // restore state.status to Parked/Finished from before this reply's originating LeaveLinkData
    // was sent, making a genuine, un-retractable reply look stale to a status-only check -- so
    // consult the rollback-immune awaited-reply marker instead (see docs/TIME_WARP_DESIGN.md §10,
    // and CarSignalHandler.handleLinkAccess for the reference implementation of this pattern).
    val awaitKey = leaveLinkAwaitKey(linkId)
    val isStale =
      if (isTimeWarpFn())
        !isAwaitingReplyFn(awaitKey, "LeaveLinkData", data.requestSeq)
      else
        state.status == Parked || state.status == Finished
    if (isStale) {
      logStaleEventDebugFn(
        s"$entityId: Discarding stale ReceiveLeaveLinkInfo for link $linkId " +
          s"(status=${state.status}, trip already finalized)."
      )
      return
    }
    // LeaveLinkData -> ReceiveLeaveLinkInfo is single-shot/terminal (same as EnterLinkData above),
    // so always safe to consume once accepted.
    consumeAwaitedReplyFn(awaitKey)
    completeLeave(linkId, data.linkLength, data.mesoExitWaitSeconds, data.mesoOriginAtEnd, state)
  }

  /** A plain MESO link only repeats the length the Car stored at entry, so the Car completes the leave itself. */
  def leaveWithoutReply(linkId: Long, linkLength: Double, state: CarState): Unit =
    completeLeave(linkId, linkLength, 0.0, originAtEnd = false, state)

  private def completeLeave(
    linkId: Long,
    linkLength: Double,
    exitWaitSeconds: Double,
    originAtEnd: Boolean,
    state: CarState
  ): Unit = {
    val tick     = currentTickFn()
    val entityId = entityIdFn()
    if (exitWaitSeconds > 0) journeyReporter.updateHaltingState(0.0, exitWaitSeconds)
    state.distance += linkLength
    journeyReporter.sumoArrivalSpeed =
      if (originAtEnd || exitWaitSeconds > 0.0) 0.0 else state.journey.mesoBoundarySpeedMps
    journeyReporter.sumoArrivalLane  = Some(s"${linkId}_0")
    journeyReporter.sumoArrivalPos   = linkLength

    getLinkEntryTickFn().foreach { entryTick =>
      val travelTimeSecs = (tick - entryTick).toDouble * state.journey.secondsPerTick
      val actualSpeed    = if (travelTimeSecs > 0) linkLength / travelTimeSecs else 0.0
      journeyReporter.updateHaltingState(actualSpeed, travelTimeSecs)
    }

    setCurrentLinkIdFn(None)
    setCurrentLinkLengthFn(0.0)
    setLinkEntryTickFn(None)
    setMesoExitTickFn(None)

    reportFn(
      Map(
        "event_type"     -> (if (originAtEnd) "meso_origin_left" else "leave_link"),
        "car_id"         -> entityId,
        "link_id"        -> linkId,
        "mode"           -> "MESO",
        "link_length"    -> linkLength,
        "total_distance" -> state.distance,
        "boundary_speed_mps" -> journeyReporter.sumoArrivalSpeed,
        "tick"           -> tick
      ),
      if (originAtEnd) "meso_origin_left" else "leave_link"
    )
    state.journey.mesoOriginActive = false
    state.journey.leaveAckRequired = true
    state.journey.leaveHandledByLink = false

    state.disruptionControlled = false
    state.entryOfferConsent = None
    if (disruptionBoundaryFn()) return

    val routeDepleted = state.currentPath.isEmpty && state.bestRoute.forall(_.isEmpty)
    if (routeDepleted && state.status != Finished) {
      val tripDest = getTripDestinationFn().getOrElse(state.destination)
      finishAndCleanupFn("reached_destination", tripDest)
    } else {
      // Default keeps one tick between leaving a link and entering the next; `htc.meso.immediate-node-transfer` makes the transfer immediate (t' = t).
      onFinishSpontaneousFn(Some(if (originAtEnd || model.mobility.util.VehicleSimulationConfig.mesoImmediateNodeTransfer) tick else tick + 1))
    }
  }
}
