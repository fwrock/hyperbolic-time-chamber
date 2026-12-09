package org.interscity.htc
package model.mobility.support.link

import model.mobility.entity.state.LinkState
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LinkMetricsRollbackSpec extends AnyFlatSpec with Matchers {
  "MICRO summaries" should "retain identical physical averages for every registration order" in {
    import model.mobility.entity.state.enumeration.SimulationModeEnum
    import model.mobility.entity.state.model.VehicleInLane
    import scala.collection.mutable
    val state = LinkState(0, from = 1, to = 2, length = 200, lanes = 1,
      speedLimit = 36, freeSpeed = 36, capacity = 100, simulationMode = SimulationModeEnum.MICRO,
      microTicksPerGlobalTick = 1,
      vehiclesByLane = Map(0 -> mutable.Queue.from((1L to 4L).map(id => VehicleInLane(id, "cars", id * 10, 10, 0, 4.5)))))
    val entries = Map(1L -> 201L, 2L -> 119L, 3L -> 311L, 4L -> 352L)
    val waits = Map(1L -> 0.1, 2L -> 0.2, 3L -> 1e-15, 4L -> 1.7)
    val summaries = (1L to 4L).toVector.permutations.map { order =>
      var result = Map.empty[String, Any]
      val reporter = new LinkMetricsReporter((data, _) => result = data, () => "7", () => 354L,
        60, 10, () => state, id => entries.get(id), id => waits(id), () => order, _ => ())
      reporter.emitSumoSummaryStep(354)
      result
    }.toVector
    summaries.distinct.size shouldBe 1
    summaries.head("meanSpeedRelative") shouldBe 1.0
    summaries.head("time") shouldBe 35.4
  }

  it should "match the previous averages exactly for large heterogeneous cohorts" in {
    import model.mobility.entity.state.enumeration.SimulationModeEnum
    import model.mobility.entity.state.model.VehicleInLane
    import scala.collection.mutable
    val random = new scala.util.Random(42L)
    for (size <- List(0, 1, 128, 1000)) {
      val vehicles = (1L to size.toLong).map(id =>
        VehicleInLane(id, "cars", id.toDouble, if (id % 7 == 0) 0.01 else random.nextDouble() * 30, 0, 4.5))
      val lanes = (0 until 3).map(lane => lane -> mutable.Queue.from(vehicles.filter(_.actorId % 3 == lane))).toMap
      val state = LinkState(0, from = 1, to = 2, length = 200, lanes = 3,
        speedLimit = 36, freeSpeed = 36, capacity = 100, simulationMode = SimulationModeEnum.MICRO,
        microTicksPerGlobalTick = 1, vehiclesByLane = lanes)
      val entries = vehicles.map(v => v.actorId -> (v.actorId % 100)).toMap
      val waits = vehicles.map(v => v.actorId -> (if (v.actorId % 2 == 0) 1e-14 else random.nextDouble() * 1000)).toMap
      val ids = random.shuffle(vehicles.map(_.actorId)).toVector
      val sorted = ids.sorted
      val all = lanes.valuesIterator.flatMap(_.iterator).toVector
      val speed = if (all.nonEmpty) all.map(_.velocity).sum / all.size else 0.0
      val travel = if (sorted.nonEmpty) sorted.map(id => math.max(0L, 354L - entries(id)).toDouble * 0.1).sum / sorted.size else 0.0
      val waiting = if (sorted.nonEmpty) sorted.map(waits).sum / sorted.size else 0.0
      var result = Map.empty[String, Any]
      val reporter = new LinkMetricsReporter((data, _) => result = data, () => "7", () => 354L,
        60, 10, () => state, id => entries.get(id), id => waits(id), () => ids, _ => ())
      reporter.emitSumoSummaryStep(354L)
      result("meanSpeed") shouldBe speed
      result("meanTravelTime") shouldBe travel
      result("meanWaitingTime") shouldBe waiting
      result("halting") shouldBe all.count(_.velocity <= 0.1)
    }
  }

  "Link reporting state" should "restore cumulative and current-tick counts before replaying undone entries and exits" in {
    var state = LinkState(0L, from = 1L, to = 2L, length = 200.0, lanes = 1,
      speedLimit = 10.0, capacity = 100.0, freeSpeed = 10.0)
    var reports = Vector.empty[Map[String, Any]]
    val reporter = new LinkMetricsReporter((data, _) => reports :+= data, () => "7", () => 10L,
      60, 10, () => state, _ => None, _ => 0.0, () => Iterable.empty, _ => ())
    reporter.ensureSummaryTick(10L)
    reporter.onVehicleLoaded(true)
    val checkpoint = JsonUtil.toJson(state)
    reporter.onVehicleLoaded(true)
    reporter.onVehicleArrived(true, 2.0)
    reporter.emitSumoSummaryStep(10L)
    val expected = reports.last
    reporter.ensureSummaryTick(11L)
    reporter.onVehicleLoaded(true)
    reporter.onVehicleArrived(true, 3.0)
    state = JsonUtil.fromJson[LinkState](checkpoint)
    reporter.onVehicleLoaded(true)
    reporter.onVehicleArrived(true, 2.0)
    reporter.emitSumoSummaryStep(10L)
    reports.last shouldBe expected
    reports.last("loaded") shouldBe 2L
    reports.last("ended") shouldBe 1L
    reports.last("inserted") shouldBe 2
    reports.last("arrived") shouldBe 1
    state.metrics.tickTravelTimeSum shouldBe 2.0
  }
}
