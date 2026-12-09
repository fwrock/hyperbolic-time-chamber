package org.interscity.htc
package core.actor.manager.report

import core.entity.event.control.report.ReportEvent
import core.runtime.accounting.*

import com.typesafe.config.ConfigFactory
import org.apache.avro.generic.GenericRecord
import org.apache.hadoop.fs.Path as HadoopPath
import org.apache.parquet.avro.AvroParquetReader
import org.apache.parquet.hadoop.ParquetFileReader
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.hadoop.util.HadoopInputFile
import org.apache.hadoop.conf.Configuration
import org.apache.pekko.actor.{ActorSystem, Props}
import org.apache.pekko.testkit.TestProbe
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files
import java.time.LocalDateTime
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

class TypedParquetReportSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private val directory = Files.createTempDirectory("htc-typed-parquet-")
  private implicit val system: ActorSystem = ActorSystem(
    "TypedParquetReportSpec",
    ConfigFactory
      .parseString(s"""
      pekko.actor.provider=local
      pekko.actor.fail-mixed-versions=off
      htc.report-manager.parquet.directory="$directory"
      htc.report-manager.parquet.payload-encoding="typed-capacity-v1"
    """)
      .withFallback(ConfigFactory.load())
  )
  override def afterAll(): Unit = { system.terminate(); () }

  "Typed Parquet reports" should "persist typed audits and lossless JSON fallbacks in the same closed file" in {
    val probe = TestProbe()
    val sink = system.actorOf(
      Props(
        classOf[ParquetReportData],
        probe.ref,
        LocalDateTime.of(2026, 1, 1, 0, 0),
        "typed-run",
        "scenario"
      ).withDispatcher("pekko.actor.io-dispatcher")
    )
    val payload = Map[String, Any](
      "vehicle_id" -> 9007199254740993L,
      "link_id" -> 2L,
      "tick" -> 10L,
      "physical_occupancy" -> 1,
      "storage_vehicles" -> 3,
      "flow_credit" -> 0.25,
      "flow_debit" -> false,
      "origin_at_end" -> false,
      "destination_arrival" -> true
    )
    val event = ReportEvent("1", 10L, 0L, data = payload, label = "meso_capacity_released")
    probe.send(
      sink,
      CommittedReportBatchDelivery(
        "run",
        1L,
        Vector(event, event.copy(data = payload + ("plugin" -> Map("nested" -> 9))),
          event.copy(label = "micro_update", data = Map(
            "speed" -> 12.3456789, "acceleration" -> -2.75, "waitingTime" -> 123.5))),
        probe.ref
      )
    )
    probe.expectMsg(15.seconds, DeliveryAccepted("run", 1L))
    probe.send(sink, FlushRuntimeReports(2L, probe.ref))
    probe.expectMsg(15.seconds, RuntimeReportsFlushed(2L))
    val stream = Files.list(directory.resolve("typed-run"))
    val file =
      try stream.iterator().asScala.toVector.head
      finally stream.close()
    val reader = AvroParquetReader.builder[GenericRecord](new HadoopPath(file.toUri)).build()
    val metadata = ParquetFileReader.open(HadoopInputFile.fromPath(new HadoopPath(file.toUri), new Configuration()))
    try {
      metadata.getFooter.getBlocks.asScala.flatMap(_.getColumns.asScala).foreach { column =>
        column.getCodec shouldBe CompressionCodecName.ZSTD
      }
    } finally metadata.close()
    try {
      val typed = reader.read()
      typed.get("data") shouldBe null
      val values = typed.get("capacity_data_v1").asInstanceOf[GenericRecord]
      values.get("vehicle_id").asInstanceOf[Long] shouldBe 9007199254740993L
      values.get("destination_arrival").asInstanceOf[Boolean] shouldBe true
      val generic = reader.read()
      generic.get("capacity_data_v1") shouldBe null
      generic.get("data").toString should include("nested")
      val scientificRecord = reader.read()
      scientificRecord.get("capacity_data_v1") shouldBe null
      val scientific = scientificRecord.get("data").toString
      scientific should include("12.3456789")
      scientific should include("-2.75")
      scientific should include("123.5")
      reader.read() shouldBe null
    } finally reader.close()
  }

  it should "retain every distinct row across batch boundaries and preserve flow events in Parquet" in {
    val probe = TestProbe()
    val sink = system.actorOf(Props(classOf[ParquetReportData], probe.ref,
      LocalDateTime.of(2026, 1, 1, 0, 0), "many-rows", "scenario"))
    val events = (1L to 2100L).map { id =>
      ReportEvent(id.toString, id, id + 10L, data = Map("precise" -> (id.toDouble + 0.123456789)),
        label = if (id % 2 == 0) null else "micro_update", node = 0, fromNode = 0)
    }.toVector :+ ReportEvent("link", 2101L, 2111L, data =
      model.hybrid.entity.event.data.VehicleLinkFlowData("123", "enter", "9007199254740993", "Car", "PoolDistributed", 7),
      label = "vehicle_link_flow")
    probe.send(sink, CommittedReportBatchDelivery("run", 9L, events, probe.ref))
    probe.expectMsg(20.seconds, DeliveryAccepted("run", 9L))
    probe.send(sink, FlushRuntimeReports(10L, probe.ref))
    probe.expectMsg(20.seconds, RuntimeReportsFlushed(10L))
    val files = Files.list(directory.resolve("many-rows"))
    val file = try files.iterator().asScala.toVector.head finally files.close()
    val reader = AvroParquetReader.builder[GenericRecord](new HadoopPath(file.toUri)).build()
    try {
      events.foreach { event =>
        val row = reader.read()
        row.get("entity_id").toString shouldBe event.entityId
        row.get("tick").asInstanceOf[Long] shouldBe event.tick
        row.get("lamport_tick").asInstanceOf[Long] shouldBe event.lamportTick
        Option(row.get("event_type")).map(_.toString) shouldBe Option(event.label)
        row.get("capacity_data_v1") shouldBe null
        row.get("data").toString shouldBe JsonUtil.toReportJson(event.data)
      }
      reader.read() shouldBe null
    } finally reader.close()
    system.stop(sink)
  }
}
