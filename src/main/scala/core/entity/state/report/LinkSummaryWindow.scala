package org.interscity.htc
package core.entity.state.report

/** Checkpointed sufficient statistics; no per-step records or vehicle histories are retained. */
case class LinkSummaryWindow(
  var begin: Long = -1L,
  var lastSampleTick: Long = -1L,
  var lastClosedEnd: Long = 0L,
  var samples: Long = 0L,
  var inserted: Long = 0L,
  var arrived: Long = 0L,
  var runningSum: Double = 0.0,
  var waitingSum: Double = 0.0,
  var haltingSum: Double = 0.0,
  var speedSum: Double = 0.0,
  var relativeSpeedSum: Double = 0.0,
  var vehicleSamples: Long = 0L,
  var travelTimeSum: Double = 0.0,
  var waitingTimeSum: Double = 0.0,
  var registeredVehicleSamples: Long = 0L,
  var processingMs: Long = 0L
)
