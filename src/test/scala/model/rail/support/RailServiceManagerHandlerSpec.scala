package org.interscity.htc.model.rail.support

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.rail.entity.event.data.RegisterRailStationData
import org.interscity.htc.model.rail.entity.event.enumeration.RailRegistrationStatus.*
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.{RailServiceKey, RailStationAssignment}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RailServiceManagerHandlerSpec extends AnyFlatSpec with Matchers {
  private val services = List(RailServiceKey("A", "outbound"), RailServiceKey("A", "inbound"))
  private val assignment = RailStationAssignment(1L, true, services, List(services.head))
  private def initial = RailServiceManagerState(lines = List("A"), stations = List(assignment))

  "RailServiceManagerHandler" should "accept only the declared station, roles and sender and tolerate duplicate registration" in {
    var state = initial
    val handler = new RailServiceManagerHandler(() => state, s => state = s, () => "10", () => 0L, (_, _) => ())
    val data = RegisterRailStationData(assignment)
    handler.register(1, false, data) shouldBe UnauthorizedSource
    handler.register(2, true, data) shouldBe UnauthorizedSource
    handler.register(2, true, RegisterRailStationData(assignment.copy(stationId = 2))) shouldBe UnexpectedStation
    handler.register(1, true, RegisterRailStationData(assignment.copy(managesStation = false))) shouldBe AssignmentMismatch
    state.registeredStations shouldBe empty
    handler.register(1, true, data) shouldBe Registered
    handler.register(1, true, RegisterRailStationData(assignment.copy(services = services.reverse))) shouldBe AlreadyRegistered
    state.registrationComplete shouldBe true
    state.registeredStations.size shouldBe 1
  }

  it should "evaluate periodically without waiting for registration and preserve the cycle after late registration" in {
    var state = initial
    var now = 0L
    val reports = scala.collection.mutable.ArrayBuffer.empty[Map[String, Any]]
    val handler = new RailServiceManagerHandler(() => state, s => state = s, () => "10", () => now,
      (data, _) => reports += data)
    handler.evaluate(125L) shouldBe Some(60L)
    reports.last("registration_complete") shouldBe false
    state.evaluationCount shouldBe 1L
    handler.register(1, true, RegisterRailStationData(assignment))
    now = 60L
    handler.evaluate(125L) shouldBe Some(120L)
    reports.last("registration_complete") shouldBe true
    state.evaluationCount shouldBe 2L
    handler.evaluate(125L) shouldBe Some(120L)
    state.evaluationCount shouldBe 2L
    now = 120L
    handler.evaluate(125L) shouldBe None
    state.nextEvaluationTick shouldBe None
    now = 125L
    handler.evaluate(125L) shouldBe None
    state.evaluationCount shouldBe 3L
  }

  it should "avoid overflow when the horizon is near the maximum tick" in {
    var state = initial.copy(evaluationIntervalTicks = Long.MaxValue)
    val handler = new RailServiceManagerHandler(() => state, s => state = s, () => "10", () => 1L, (_, _) => ())
    handler.evaluate(Long.MaxValue) shouldBe None
  }

  it should "round-trip registration and scheduling state through the engine JSON codec" in {
    val state = initial.copy(registeredStations = Map("1" -> assignment), evaluationCount = 2L,
      lastEvaluationTick = Some(60L), nextEvaluationTick = Some(120L))
    val restored = JsonUtil.fromJson[RailServiceManagerState](JsonUtil.toJson(state))
    restored shouldBe state
    restored.isSetScheduleOnTimeManager shouldBe true
    restored.registeredStations("1").dispatchServices.head.direction shouldBe "outbound"
    JsonUtil.fromJson[RegisterRailStationData](JsonUtil.toJson(RegisterRailStationData(assignment))) shouldBe
      RegisterRailStationData(assignment)
  }

  it should "reject invalid schedules and assignments at construction" in {
    an[IllegalArgumentException] should be thrownBy initial.copy(evaluationIntervalTicks = 0L)
    an[IllegalArgumentException] should be thrownBy initial.copy(lines = List("B"))
    an[IllegalArgumentException] should be thrownBy initial.copy(stations = List(assignment, assignment))
    an[IllegalArgumentException] should be thrownBy assignment.copy(dispatchServices = List(RailServiceKey("B", "outbound")))
  }
}
