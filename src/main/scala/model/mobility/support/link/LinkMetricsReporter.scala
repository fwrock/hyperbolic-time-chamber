package org.interscity.htc
package model.mobility.support.link

import core.types.Tick
import org.interscity.htc.model.mobility.entity.state.LinkState
import org.interscity.htc.model.mobility.entity.state.model.DynamicLinkCost
import org.interscity.htc.model.mobility.util.DynamicWeightCache
import org.interscity.htc.core.metrics.model.hybrid.LinkMetrics

import scala.util.Try

/** Counters belong to checkpointed LinkState so replay cannot count an entry twice. */
class LinkMetricsReporter(
  reportFn:                   (Map[String, Any], String) => Unit,
  entityIdFn:                 () => String,
  currentTickFn:              () => Tick,
  cacheTtl:                   Int,
  costPublishInterval:        Int,
  getLinkStateFn:             () => LinkState,
  getVehicleEntryTickFn:      Long => Option[Tick],
  getVehicleWaitingSecondsFn: Long => Double,
  getRegisteredVehicleIdsFn:  () => Iterable[Long],
  logWarnFn:                  String => Unit,
  publishCostFn:              (DynamicLinkCost, Int) => Try[Unit] =
    (cost, ttl) => DynamicWeightCache.publishCost(cost, ttl),
  summaryWindowTicks: Long = 1L
) {

  require(summaryWindowTicks >= 1L, "summary window must contain at least one physics tick")

  private def metrics = getLinkStateFn().metrics
  private def lastCostPublishTick: Tick = metrics.lastCostPublishTick
  private def lastCostPublishTick_=(value: Tick): Unit = metrics.lastCostPublishTick = value
  private def summaryTick: Tick = metrics.summaryTick
  private def summaryTick_=(value: Tick): Unit = metrics.summaryTick = value
  private def tickLoaded: Int = metrics.tickLoaded
  private def tickLoaded_=(value: Int): Unit = metrics.tickLoaded = value
  def tickInserted: Int = metrics.tickInserted
  def tickInserted_=(value: Int): Unit = metrics.tickInserted = value
  def tickArrived: Int = metrics.tickArrived
  def tickArrived_=(value: Int): Unit = metrics.tickArrived = value
  def tickTravelTimeSum: Double = metrics.tickTravelTimeSum
  def tickTravelTimeSum_=(value: Double): Unit = metrics.tickTravelTimeSum = value
  def tickProcessingDurationMs: Long = metrics.tickProcessingDurationMs
  def tickProcessingDurationMs_=(value: Long): Unit = metrics.tickProcessingDurationMs = value
  def cumulativeLoadedVehicles: Long = metrics.cumulativeLoadedVehicles
  def cumulativeLoadedVehicles_=(value: Long): Unit = metrics.cumulativeLoadedVehicles = value
  private def cumulativeLoaded: Long = metrics.cumulativeLoaded
  private def cumulativeLoaded_=(value: Long): Unit = metrics.cumulativeLoaded = value
  private def cumulativeArrived: Long = metrics.cumulativeArrived
  private def cumulativeArrived_=(value: Long): Unit = metrics.cumulativeArrived = value
  private def cumulativeDiscarded: Long = metrics.cumulativeDiscarded
  private def cumulativeDiscarded_=(value: Long): Unit = metrics.cumulativeDiscarded = value

  def ensureSummaryTick(tick: Tick): Unit = {
    if (summaryWindowTicks > 1L) ensureWindow(tick)
    if (summaryTick != tick) {
      summaryTick            = tick
      tickLoaded             = 0
      tickInserted           = 0
      tickArrived            = 0
      tickTravelTimeSum      = 0.0
      tickProcessingDurationMs = 0L
    }

  }

  /** Called once per vehicle entry. Increments all load/insert counters and Prometheus gauges. */
  def onVehicleLoaded(isMicro: Boolean): Unit = {
    if (summaryWindowTicks > 1L) {
      ensureWindow(currentTickFn())
      metrics.summaryWindow.inserted += 1L
    }
    tickLoaded             += 1
    cumulativeLoadedVehicles += 1
    tickInserted           += 1
    cumulativeLoaded       += 1
    val mode = if (isMicro) "MICRO" else "MESO"
    LinkMetrics.vehiclesEntered.labels(mode).inc()
    if (isMicro) LinkMetrics.vehiclesActive.inc()
  }

  /** Called once per vehicle exit. Increments arrival counters and Prometheus gauges. */
  def onVehicleArrived(isMicro: Boolean, travelTime: Double): Unit = {
    if (summaryWindowTicks > 1L) {
      ensureWindow(currentTickFn())
      metrics.summaryWindow.arrived += 1L
    }
    tickArrived     += 1
    cumulativeArrived += 1
    val mode = if (isMicro) "MICRO" else "MESO"
    LinkMetrics.vehiclesExited.labels(mode).inc()
    if (isMicro) LinkMetrics.vehiclesActive.dec()
    if (travelTime > 0) {
      tickTravelTimeSum += travelTime
      LinkMetrics.travelTimeTicks.labels(mode).observe(travelTime)
    }
  }

  def emitSumoSummaryStep(tick: Tick): Unit = {
    if (summaryWindowTicks > 1L) ensureWindow(tick)
    val state   = getLinkStateFn()
    val secondsPerTick = if (state.isMicroMode) state.microTimeStep * state.microTicksPerGlobalTick else 1.0
    val running = state.totalVehicles
    var halting = 0
    var speedSum = 0.0
    var speedCount = 0
    if (state.isMicroMode) {
      val vehicles = state.vehiclesByLane.valuesIterator.flatMap(_.iterator)
      while (vehicles.hasNext) {
        val vehicle = vehicles.next()
        if (vehicle.velocity <= 0.1) halting += 1
        speedSum += vehicle.velocity
        speedCount += 1
      }
    }
    val meanSpeed = if (state.isMicroMode) {
      if (speedCount > 0) speedSum / speedCount else 0.0
    } else state.currentSpeed
    val freeSpeedMps = if (state.isMicroMode) state.freeSpeed / 3.6 else state.freeSpeed
    val meanSpeedRelative = if (freeSpeedMps > 0) meanSpeed / freeSpeedMps else 0.0
    // Registration sets can have a different traversal order after replay; floating sums must not.
    val vehicleIds        = getRegisteredVehicleIdsFn().toVector.sorted
    var travelTimeSum = 0.0
    var waitingTimeSum = 0.0
    val ids = vehicleIds.iterator
    while (ids.hasNext) {
      val id = ids.next()
      travelTimeSum += math.max(0L, tick - getVehicleEntryTickFn(id).getOrElse(tick)).toDouble * secondsPerTick
      waitingTimeSum += getVehicleWaitingSecondsFn(id)
    }
    val meanTravelTime = if (vehicleIds.nonEmpty) travelTimeSum / vehicleIds.size else 0.0
    val meanWaitingTime = if (vehicleIds.nonEmpty) waitingTimeSum / vehicleIds.size else 0.0
    val waiting = math.max(0L, cumulativeLoadedVehicles - cumulativeLoaded).toInt
    if (summaryWindowTicks > 1L) {
      val w = metrics.summaryWindow
      require(tick > w.lastSampleTick, "summary tick sampled twice or without rollback restoration")
      w.lastSampleTick = tick
      w.samples += 1L
      w.runningSum += running
      w.waitingSum += waiting + state.pendingMicroEntries.size
      w.haltingSum += halting
      w.speedSum += (if (state.isMicroMode) speedSum else meanSpeed * running)
      w.relativeSpeedSum += meanSpeedRelative * (if (state.isMicroMode) speedCount else running)
      w.vehicleSamples += (if (state.isMicroMode) speedCount else running)
      w.travelTimeSum += travelTimeSum
      w.waitingTimeSum += waitingTimeSum
      w.registeredVehicleSamples += vehicleIds.size
      w.processingMs += tickProcessingDurationMs
      return
    }
    reportFn(
      Map(
        "event_type"      -> "sumo_summary_step",
        "scope"           -> "link",
        "link_id"         -> entityIdFn(),
        "mode"            -> state.simulationMode.toString,
        "time"            -> (tick.toDouble * secondsPerTick),
        "loaded"          -> cumulativeLoadedVehicles,
        "inserted"        -> tickInserted,
        "running"         -> running,
        "waiting"         -> (waiting + state.pendingMicroEntries.size),
        "ended"           -> cumulativeArrived,
        "arrived"         -> tickArrived,
        "collisions"      -> 0,
        "teleports"       -> 0,
        "halting"         -> halting,
        "stopped"         -> 0,
        "meanWaitingTime" -> meanWaitingTime,
        "meanTravelTime"  -> meanTravelTime,
        "meanSpeed"       -> meanSpeed,
        "meanSpeedRelative" -> meanSpeedRelative,
        "discarded"       -> cumulativeDiscarded,
        "duration"        -> tickProcessingDurationMs,
        "tick"            -> tick
      ),
      "sumo_summary_step"
    )
  }

  private def ensureWindow(tick: Tick): Unit = {
    val w = metrics.summaryWindow
    if (w.begin >= 0L && tick / summaryWindowTicks != w.begin / summaryWindowTicks)
      flushSummaryWindow(tick)
    val next = metrics.summaryWindow
    if (next.begin < 0L)
      next.begin = math.max(tick / summaryWindowTicks * summaryWindowTicks, next.lastClosedEnd)
  }

  /** endTickExclusive is a safe cut: regular boundary, idle link, or finalized horizon. */
  def flushSummaryWindow(endTickExclusive: Tick): Unit = {
    if (summaryWindowTicks == 1L) return
    val w = metrics.summaryWindow
    if (w.begin < 0L) return
    val end = math.min(endTickExclusive, (w.begin / summaryWindowTicks + 1L) * summaryWindowTicks)
    if (end <= w.begin) return
    val state = getLinkStateFn()
    val step = if (state.isMicroMode) state.microTimeStep * state.microTicksPerGlobalTick else 1.0
    val ticks = (end - w.begin).toDouble
    if (w.samples > 0L || w.inserted > 0L || w.arrived > 0L) {
      reportFn(Map(
        "event_type" -> "sumo_summary_window", "scope" -> "link",
        "link_id" -> entityIdFn(), "mode" -> state.simulationMode.toString,
        "tick" -> (end - 1L), "time" -> (end * step),
        "window_begin" -> (w.begin * step), "window_end" -> (end * step),
        "window_ticks" -> (end - w.begin), "configured_window_ticks" -> summaryWindowTicks,
        "partial" -> (end - w.begin < summaryWindowTicks),
        "sampled_steps" -> w.samples, "sampled_seconds" -> (w.samples * step),
        "loaded" -> cumulativeLoadedVehicles, "ended" -> cumulativeArrived,
        "discarded" -> cumulativeDiscarded, "inserted" -> w.inserted, "arrived" -> w.arrived,
        "running" -> (w.runningSum / ticks), "waiting" -> (w.waitingSum / ticks),
        "halting" -> (w.haltingSum / ticks),
        "meanSpeed" -> (if (w.vehicleSamples > 0L) w.speedSum / w.vehicleSamples else 0.0),
        "meanSpeedRelative" -> (if (w.vehicleSamples > 0L) w.relativeSpeedSum / w.vehicleSamples else 0.0),
        "meanTravelTime" -> (if (w.registeredVehicleSamples > 0L) w.travelTimeSum / w.registeredVehicleSamples else 0.0),
        "meanWaitingTime" -> (if (w.registeredVehicleSamples > 0L) w.waitingTimeSum / w.registeredVehicleSamples else 0.0),
        "vehicle_samples" -> w.vehicleSamples, "registered_vehicle_samples" -> w.registeredVehicleSamples,
        "vehicle_seconds" -> (w.runningSum * step), "halting_vehicle_seconds" -> (w.haltingSum * step),
        "speed_sum" -> w.speedSum, "relative_speed_sum" -> w.relativeSpeedSum,
        "travel_time_sum" -> w.travelTimeSum, "waiting_time_sum" -> w.waitingTimeSum,
        "duration" -> w.processingMs
      ), "sumo_summary_window")
    }
    metrics.summaryWindow = core.entity.state.report.LinkSummaryWindow(lastClosedEnd = end)
  }

  def emitMicroExitWaits(tick: Tick): Unit = {
    val state = getLinkStateFn()
    state.vehiclesByLane.toVector.sortBy(_._1).foreach { case (lane, vehicles) =>
      vehicles.iterator.filter(_.pendingExitTick.exists(_ < tick)).foreach { vehicle =>
        reportFn(Map("car_id" -> vehicle.actorId.toString, "link_id" -> entityIdFn(),
          "position" -> vehicle.position, "velocity" -> 0.0, "lane" -> lane,
          "vehicle_length" -> vehicle.vehicleLength, "exit_tick" -> vehicle.pendingExitTick.get,
          "tick" -> tick), "micro_exit_wait")
      }
    }
  }

  /** Publishes the dynamic cost only if `costPublishInterval` ticks have elapsed since the last
    * publish. Shared by both MESO (called on vehicle enter/leave) and MICRO (called every global
    * tick) link dynamics, so neither mode floods Redis/Kafka with a publish per event.
    */
  def maybePublishDynamicCost(tick: Tick): Unit =
    if (tick - lastCostPublishTick >= costPublishInterval) {
      publishDynamicCost()
      lastCostPublishTick = tick
    }

  def publishDynamicCost(): Unit = {
    val state       = getLinkStateFn()
    val freeFlowSpeed = state.freeSpeed / 3.6
    // MICRO velocity is m/s; MESO speed is km/h. An empty link has no stopped traffic.
    val routingSpeed = if (state.isMicroMode) {
      if (state.totalVehiclesInMicro == 0) freeFlowSpeed else state.currentSpeed
    } else state.currentSpeed / 3.6
    val dynamicCost = DynamicLinkCost.fromLinkState(
      linkId          = entityIdFn().toLong,
      length          = state.length,
      currentSpeed    = routingSpeed,
      freeFlowSpeed   = freeFlowSpeed,
      vehicleCount    = state.registered.size,
      capacity        = state.capacity,
      congestionFactor = state.congestionFactor,
      tick            = currentTickFn()
    )
    publishCostFn(dynamicCost, cacheTtl) match {
      case scala.util.Success(_) =>
      case scala.util.Failure(e) =>
        logWarnFn(s"Failed to publish dynamic cost to Kafka: ${e.getMessage}")
    }
  }
}
