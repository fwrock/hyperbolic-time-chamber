package org.interscity.htc
package model.mobility.support.link

import model.mobility.entity.state.LinkState
import model.mobility.entity.state.enumeration.SimulationModeEnum
import model.mobility.entity.state.model.VehicleInLane
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class LinkSummaryWindowSpec extends AnyFlatSpec with Matchers {
  private class Fixture(window: Long = 100L) {
    var tick = 0L
    var state = LinkState(0, from = 1, to = 2, length = 200, lanes = 1,
      speedLimit = 72, freeSpeed = 72, capacity = 100,
      simulationMode = SimulationModeEnum.MICRO, microTicksPerGlobalTick = 1)
    var reports = Vector.empty[(Map[String, Any], String)]
    var ids = Vector.empty[Long]
    val reporter = new LinkMetricsReporter((data, label) => reports :+= ((data, label)),
      () => "7", () => tick, 60, 10, () => state, _ => Some(0L), _ => 2.0,
      () => ids, _ => (), summaryWindowTicks = window)
    def sample(at: Long, speeds: Double*): Unit = {
      tick = at
      reporter.ensureSummaryTick(tick)
      ids = speeds.indices.map(_.toLong + 1L).toVector
      state = state.copy(vehiclesByLane = Map(0 -> mutable.Queue.from(speeds.zipWithIndex.map { (speed, i) =>
        VehicleInLane(i.toLong + 1L, "cars", i * 10.0, speed, 0, 4.5)
      })))
      reporter.emitSumoSummaryStep(tick)
    }
  }

  "Link summary windows" should "replace 100 physics-step records with one complete aggregate" in {
    val f = new Fixture()
    for (tick <- 0L until 100L) f.sample(tick, 10.0)
    f.reports shouldBe empty
    f.reporter.flushSummaryWindow(100L)
    f.reports.size shouldBe 1
    val (row, label) = f.reports.head
    label shouldBe "sumo_summary_window"
    row("window_begin") shouldBe 0.0
    row("window_end") shouldBe 10.0
    row("partial") shouldBe false
    row("sampled_steps") shouldBe 100L
    row("meanSpeed") shouldBe 10.0
    row("running") shouldBe 1.0
    row("vehicle_seconds") shouldBe 10.0
    f.reporter.flushSummaryWindow(100L)
    f.reports.size shouldBe 1
  }

  it should "weight speed by vehicle observations and include every entry and exit" in {
    val f = new Fixture()
    f.reporter.ensureSummaryTick(0L)
    f.reporter.onVehicleLoaded(true)
    f.sample(0L, 10.0)
    f.tick = 1L
    f.reporter.ensureSummaryTick(1L)
    f.reporter.onVehicleLoaded(true)
    f.reporter.onVehicleLoaded(true)
    f.reporter.onVehicleArrived(true, 1.0)
    f.sample(1L, 20.0, 20.0, 20.0)
    f.reporter.flushSummaryWindow(2L)
    val row = f.reports.head._1
    row("inserted") shouldBe 3L
    row("arrived") shouldBe 1L
    row("meanSpeed") shouldBe 17.5
    row("running") shouldBe 2.0
    row("meanWaitingTime") shouldBe 2.0
    row("registered_vehicle_samples") shouldBe 4L
    row("partial") shouldBe true
    row("window_end") shouldBe 0.2
  }

  it should "close before counting the next window and keep idle segments disjoint" in {
    val f = new Fixture(10L)
    f.sample(0L, 10.0)
    f.sample(10L, 20.0)
    f.reports.size shouldBe 1
    f.reports.head._1("meanSpeed") shouldBe 10.0
    f.reports.head._1("window_end") shouldBe 1.0
    f.reporter.flushSummaryWindow(12L)
    f.sample(15L, 5.0)
    f.reporter.flushSummaryWindow(16L)
    for ((row, begin, end) <- f.reports.map(_._1).zip(Vector(0.0, 1.0, 1.2)).zip(Vector(1.0, 1.2, 1.6)).map {
      case ((row, begin), end) => (row, begin, end)
    }) {
      row("window_begin").asInstanceOf[Double] shouldBe (begin +- 1e-12)
      row("window_end").asInstanceOf[Double] shouldBe (end +- 1e-12)
    }
  }

  it should "retain pending statistics across checkpoint restore without double-counting replay" in {
    val f = new Fixture()
    f.sample(0L, 10.0)
    val checkpoint = JsonUtil.toJson(f.state)
    f.sample(1L, 20.0)
    f.reporter.flushSummaryWindow(2L)
    val expected = f.reports.last
    f.state = JsonUtil.fromJson[LinkState](checkpoint)
    f.sample(1L, 20.0)
    f.reporter.flushSummaryWindow(2L)
    f.reports.last shouldBe expected
  }

  it should "flush entry counters even when the horizon leaves no sampled step" in {
    val f = new Fixture()
    f.reporter.ensureSummaryTick(0L)
    f.reporter.onVehicleLoaded(true)
    f.reporter.flushSummaryWindow(1L)
    f.reports.head._1("inserted") shouldBe 1L
    f.reports.head._1("sampled_steps") shouldBe 0L
    f.reports.head._1("meanSpeed") shouldBe 0.0
  }

  it should "reject a zero-length window" in {
    an[IllegalArgumentException] should be thrownBy new Fixture(0L)
  }
}
