package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.*
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.event.data.*
import org.interscity.htc.model.rail.entity.event.enumeration.*
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class RailOperationsSpec extends AnyFlatSpec with Matchers {
  private val serviceKey = RailServiceKey("A", "outbound")

  "Managed rail dispatch" should "apply windows to future departures and restore interval and capacity at expiry" in {
    val change = RailServiceChange("maintenance", 1, serviceKey, 15, 40, Some(20L), Some(100), Some(2))
    var state = RailDispatchState(schedules = Map("10" -> RailDispatchSchedule(1, List(change))))
    var stock = 4
    val departures = mutable.ArrayBuffer.empty[(Long, RailServiceConditions)]
    val handler = new RailManagedDispatchHandler(() => state, s => state = s, () => List(serviceKey), _ => (10L, 10L),
      _ => stock > 0, (_, conditions, tick) => { stock -= 1; departures += tick -> conditions; true }, (_, _, _, _) => ())
    handler.evaluate(0, 100, true) shouldBe Some(10L)
    handler.evaluate(10, 100, true) shouldBe Some(15L)
    handler.evaluate(15, 100, true) shouldBe Some(30L)
    handler.evaluate(20, 100, true) shouldBe Some(30L)
    handler.evaluate(30, 100, true) shouldBe Some(40L)
    handler.evaluate(30, 100, true) shouldBe Some(40L)
    handler.evaluate(40, 100, true) shouldBe Some(50L)
    departures.map(_._1).toList shouldBe List(10L, 30L, 40L)
    departures(1)._2 shouldBe RailServiceConditions(20, Some(100), Some(2))
    departures(2)._2 shouldBe RailServiceConditions(10)
    JsonUtil.fromJson[RailDispatchState](JsonUtil.toJson(state)) shouldBe state
  }

  it should "shorten a headway without generating retrospective departures or changing the other direction" in {
    val reverse = RailServiceKey("A", "inbound")
    val change = RailServiceChange("more-service", 1, serviceKey, 20, 100, Some(10L))
    val state = RailDispatchState(Map("10" -> RailDispatchSchedule(1, List(change))), Map(serviceKey.key -> 5L))
    RailDispatchTiming.conditions(state, serviceKey, 30, 35).headwayTicks shouldBe 10L
    RailDispatchTiming.conditions(state, reverse, 30, 35).headwayTicks shouldBe 30L
    RailDispatchTiming.departureTick(state, serviceKey, 30, 10, 35) shouldBe 35L
    RailDispatchTiming.conditions(state, serviceKey, 30, 100).headwayTicks shouldBe 30L
  }

  it should "keep a failed composition in the garage until release and anchor the next headway to its real departure" in {
    var state = RailDispatchState()
    var stock = 1
    val times = mutable.ArrayBuffer.empty[Long]
    val handler = new RailManagedDispatchHandler(() => state, s => state = s, () => List(serviceKey), _ => (10L,10L),
      _ => stock > 0, (_, _, tick) => { times += tick; stock -= 1; true }, (_, _, _, _) => (),
      (_, tick) => Option.when(tick < 50)(50L))
    handler.evaluate(10,100,true) shouldBe Some(50L)
    times shouldBe empty
    state.observations(serviceKey.key).nextDepartureTick shouldBe Some(50L)
    handler.evaluate(50,100,true) shouldBe None
    times.toList shouldBe List(50L)
    state.lastDepartures(serviceKey.key) shouldBe 50L
    state.observations(serviceKey.key).nextDepartureTick shouldBe None
  }

  "Rail technical timing" should "preserve progress and integrate the union of overlapping stops" in {
    val holds = List(RailTechnicalHold("a", serviceKey, 20, 40), RailTechnicalHold("b", serviceKey, 30, 50))
    val initial = RailVehicleMotion(100, 0)
    RailTechnicalTiming.nextWake(initial, holds, 0) shouldBe Some(20L)
    val stopped = RailTechnicalTiming.advance(initial, holds, 20)
    stopped.remainingTicks shouldBe 80.0
    RailTechnicalTiming.nextWake(stopped, holds, 20) shouldBe Some(30L)
    val staleArrival = RailTechnicalTiming.advance(stopped, holds, 100)
    staleArrival.remainingTicks shouldBe 30.0
    RailTechnicalTiming.nextWake(staleArrival, holds, 100) shouldBe Some(130L)
    RailTechnicalTiming.advance(staleArrival, holds, 130).remainingTicks shouldBe 0.0
  }

  it should "credit progress before a newly received failure and leave passengers' elapsed movement intact" in {
    val partial = RailTechnicalTiming.advance(RailVehicleMotion(100, 0), Nil, 25)
    partial.remainingTicks shouldBe 75.0
    val hold = List(RailTechnicalHold("failure", serviceKey, 25, 45))
    val resumed = RailTechnicalTiming.advance(partial, hold, 45)
    resumed.remainingTicks shouldBe 75.0
    RailTechnicalTiming.nextWake(resumed, hold, 45) shouldBe Some(120L)
  }

  "Planned station maintenance" should "expire without clearing a separate protest restriction" in {
    val protest = RailStationControlHandler.applyCommand(RailStationControl(), SetStationRestriction(RailRestrictionCause.Protest, 1, true), true, 0)._1
    val schedule = RailStationSchedule(1, List(RailStationClosure("repair", 1, 10, 20)))
    val closed = RailStationMaintenance.evaluate(protest, schedule, 10)
    closed.scheduledClosed shouldBe true
    val cleared = RailStationMaintenance.evaluate(closed, schedule, 20)
    cleared.scheduledClosed shouldBe false
    cleared.accessAllowed shouldBe false
    RailStationMaintenance.nextBoundary(schedule, 0) shouldBe Some(10L)
  }

  "RailOperationsHandler" should "send each schedule only to its registered targets and seed matching vehicles" in {
    val assignment = RailStationAssignment(1, true, List(serviceKey), List(serviceKey))
    val change = RailServiceChange("change", 1, serviceKey, 10, 30, Some(20L))
    val hold = RailTechnicalHold("repair", serviceKey, 40, 60, Some(200L), RailRestrictionCause.Maintenance)
    var state = RailServiceManagerState(lines = List("A"), stations = List(assignment),
      serviceChanges = List(change), technicalHolds = List(hold), stationClosures = List(RailStationClosure("station", 1, 70, 90)))
    val station = mutable.ArrayBuffer.empty[AnyRef]
    val vehicle = mutable.ArrayBuffer.empty[AnyRef]
    val handler = new RailOperationsHandler(() => state, s => state = s, (_, data, _) => station += data, (_, data, _) => vehicle += data)
    handler.publishSchedules()
    station shouldBe empty
    state = state.copy(registeredStations = Map("1" -> assignment))
    handler.publishSchedules()
    handler.publishSchedules()
    station.size shouldBe 2
    handler.registerVehicle(200, serviceKey, false) shouldBe false
    handler.registerVehicle(200, serviceKey, true) shouldBe true
    handler.registerVehicle(200, serviceKey, true) shouldBe true
    vehicle.size shouldBe 1
    handler.registerVehicle(201, serviceKey, true) shouldBe true
    vehicle.size shouldBe 1
    JsonUtil.fromJson[RailServiceManagerState](JsonUtil.toJson(state)) shouldBe state
  }

  it should "reject invalid schedules and foreign dispatch targets" in {
    an[IllegalArgumentException] should be thrownBy RailServiceChange("bad", 1, serviceKey, 1, 2, capacity = Some(10))
    an[IllegalArgumentException] should be thrownBy SetRailTechnicalSchedule(RailTechnicalSchedule())
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(
      List(RailLineDefinition("A", 10, List(1L, 2L), List("outbound"))),
      serviceChanges = List(RailServiceChange("unowned", 1, serviceKey, 10, 20, Some(10L))))
  }
}
