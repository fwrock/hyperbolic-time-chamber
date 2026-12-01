package org.interscity.htc
package core.actor.manager.report

import core.entity.event.control.report.ReportEvent
import core.runtime.accounting.*
import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ActorSystem, Props}
import org.apache.pekko.testkit.{TestKit, TestProbe}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.nio.file.Files
import scala.concurrent.duration.*

/** Legacy callers may still send committed envelopes; they acknowledge admission only. */
class KafkaOutboxReporterSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private val root = Files.createTempDirectory("unused-live-outbox").resolve("must-not-be-created")
  private implicit val system: ActorSystem = ActorSystem("KafkaLiveReporterSpec", ConfigFactory.parseString(s"""
    pekko.actor.provider = local
    htc.report-manager.kafka.bootstrap-servers = "127.0.0.1:1"
    htc.report-manager.kafka.outbox.directory = "${root.toString}"
    htc.report-manager.kafka.live.queue-capacity = 2
    htc.report-manager.kafka.live.queue-bytes = 1 KiB
  """).withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = TestKit.shutdownActorSystem(system)

  "live reporter" should "acknowledge compatibility envelopes and drain without broker or disk delivery" in {
    val owner = TestProbe()
    val sink = system.actorOf(Props(new KafkaReportData(null, null, "offline-run", "scenario")))
    owner.send(sink, CommittedReportBatchDelivery("run", 1L,
      Vector(ReportEvent("a", 1L, 0L, data = Map("value" -> 1))), owner.ref))
    owner.expectMsg(2.seconds, DeliveryAccepted("run", 1L))
    owner.lastSender shouldBe sink
    owner.send(sink, FlushRuntimeReports(2L, owner.ref))
    owner.expectMsg(1.second, RuntimeReportsFlushed(2L))
    Files.exists(root) shouldBe false
  }
}
