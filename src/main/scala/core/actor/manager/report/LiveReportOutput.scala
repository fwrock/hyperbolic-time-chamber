package org.interscity.htc
package core.actor.manager.report

import avro.simulation.SimulationReportEventAvro
import core.entity.event.control.report.ReportEvent
import core.kafka.BestEffortKafkaPublisher
import org.apache.pekko.Done
import org.apache.pekko.actor.{CoordinatedShutdown, ExtendedActorSystem, Extension, ExtensionId, ExtensionIdProvider}
import scala.concurrent.Future
import scala.util.control.NonFatal

/** Direct, bounded admission bypasses both actor mailboxes and runtime report receipts. */
final class LiveReportOutput(system: ExtendedActorSystem) extends Extension {
  val offered = new java.util.concurrent.atomic.AtomicLong()
  private val config = core.api.SimulatorSettingsRegistry.overlay(system.settings.config)
  private val maxAge = config.getDuration("htc.report-manager.kafka.live.max-age").toNanos
  private val rate = new BestEffortKafkaPublisher.RateGate(config.getInt("htc.report-manager.kafka.live.max-events-per-second"))
  @volatile private var identity: Option[(String, String)] = None
  private lazy val publisher = new BestEffortKafkaPublisher(
    config.getInt("htc.report-manager.kafka.live.queue-capacity"),
    config.getBytes("htc.report-manager.kafka.live.queue-bytes"),
    maxAge,
    () => BestEffortKafkaPublisher.kafka(config.getString("htc.report-manager.kafka.bootstrap-servers")))
  @volatile private var initialized = false

  def register(simulationId: String, scenarioId: String): Unit = {
    identity = Some(simulationId -> scenarioId)
    publisher
    initialized = true
  }

  def offer(event: ReportEvent): Unit = {
    offered.incrementAndGet()
    val now = System.nanoTime()
    val age = math.max(0L, now - event.timestamp)
    if (age >= maxAge || !rate.admit(now)) return
    identity.foreach { case (simulationId, scenarioId) =>
    try {
      // Model payloads can be mutable; snapshot before handing them to the background thread.
      val wire = SimulationReportEventAvro.fromReportEvent(event, simulationId).copy(scenarioId = scenarioId,
        realTimeMs = System.currentTimeMillis() - age / 1000000L)
      SimulationReportEventAvro.serialize(wire).foreach { payload =>
        publisher.offer(BestEffortKafkaPublisher.Record(KafkaReportData.topicFor(event.label), event.entityId, payload))
      }
    } catch { case NonFatal(_) => () }
    }
  }

  CoordinatedShutdown(system).addTask(CoordinatedShutdown.PhaseBeforeServiceUnbind, "discard-live-output") { () =>
    if (initialized) publisher.close()
    Future.successful(Done)
  }
}

object LiveReportOutput extends ExtensionId[LiveReportOutput] with ExtensionIdProvider {
  def lookup: ExtensionId[? <: Extension] = LiveReportOutput
  def createExtension(system: ExtendedActorSystem): LiveReportOutput = new LiveReportOutput(system)
}
