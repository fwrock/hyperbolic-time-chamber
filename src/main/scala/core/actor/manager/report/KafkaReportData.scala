package org.interscity.htc
package core.actor.manager.report

import core.entity.event.control.report.ReportEvent
import core.kafka.KafkaTopicNaming
import core.runtime.accounting.*
import org.apache.pekko.actor.ActorRef
import java.time.LocalDateTime
import scala.concurrent.Future

/** Compatibility endpoint; model live output uses direct bounded admission instead. */
class KafkaReportData(
  override val reportManager: ActorRef,
  override val startRealTime: LocalDateTime,
  val simulationId: String,
  val scenarioId: String
) extends ReportData("kafka-report-data", reportManager, startRealTime) {
  private val live = LiveReportOutput(context.system)
  live.register(simulationId, scenarioId)
  override protected def onReport(event: ReportEvent): Unit = live.offer(event)
  override protected def flushCommittedReports(): Future[Unit] = Future.successful(())
}

object KafkaReportData {
  def topicFor(label: String): String = label match {
    case l if l != null && l.contains("link") => KafkaTopicNaming.Simulation.LinkStates
    case l if l != null && l.contains("vehicle") => KafkaTopicNaming.Simulation.VehicleStates
    case l if l != null && l.contains("person") => KafkaTopicNaming.Simulation.PersonStates
    case _ => KafkaTopicNaming.Simulation.Metrics
  }
}
