package org.interscity.htc.model.disruption

import org.interscity.htc.core.util.SimulationClock
import io.prometheus.client.{Counter, Histogram}

final case class DisruptionWait(personId: String, vehicleId: Long, scope: String,
  beginTick: Long, linkId: Option[Long] = None)

object DisruptionOutcomes {
  val waitSeconds: Histogram = Histogram.build().name("htc_disruption_wait_seconds")
    .help("Measured disruption wait intervals in simulated seconds; horizon intervals are censored")
    .labelNames("scope", "outcome").buckets(0, 1, 5, 10, 30, 60, 120, 300, 600, 1800, 3600).register()
  val removedActivities: Counter = Counter.build().name("htc_disruption_removed_activities_total")
    .help("Activities removed by disruption recovery, by response")
    .labelNames("response").register()

  def reportWait(wait: DisruptionWait, endTick: Long, truncated: Boolean,
    report: (Map[String, Any], String) => Unit): Unit = {
    require(endTick >= wait.beginTick, "disruption wait ends before it starts")
    val ticks = endTick - wait.beginTick
    val seconds = ticks.toDouble * SimulationClock.current.secondsPerTick
    val outcome = if (truncated) "horizon" else "resumed"
    waitSeconds.labels(wait.scope, outcome).observe(seconds)
    report(Map("person_id" -> wait.personId, "vehicle_id" -> wait.vehicleId,
      "scope" -> wait.scope, "begin_tick" -> wait.beginTick, "end_tick" -> endTick,
      "duration_ticks" -> ticks, "duration_seconds" -> seconds,
      "seconds_per_tick" -> SimulationClock.current.secondsPerTick,
      "horizon_truncated" -> truncated, "outcome" -> outcome,
      "link_id" -> wait.linkId.map(Long.box).orNull, "tick" -> endTick,
      "disruption_metrics_version" -> 1), "disruption_wait_interval")
  }
}
