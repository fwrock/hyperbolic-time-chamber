package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.{RailDispatchPoint, RailLineDefinition}
import org.interscity.htc.model.rail.entity.state.model.RailServiceKey
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RailScenarioPreparationSpec extends AnyFlatSpec with Matchers {
  private def line(id: String, operator: Long, stations: Long*): RailLineDefinition =
    RailLineDefinition(id, operator, stations.toList, List("outbound", "inbound"))

  "RailScenarioPreparation" should "assign a shared station to the longest line while retaining each operator's services" in {
    val plan = RailScenarioPreparation.prepare(List(line("A", 10, 1, 2, 3), line("B", 20, 2, 4)),
      List(RailDispatchPoint(4, RailServiceKey("B", "inbound"))))
    plan.stationBindings("2").stationManagerId shouldBe 10L
    val a = plan.operatorStates("10").stations.find(_.stationId == 2).get
    val b = plan.operatorStates("20").stations.find(_.stationId == 2).get
    a.managesStation shouldBe true
    b.managesStation shouldBe false
    a.services.map(_.lineId).toSet shouldBe Set("A")
    b.services.map(_.lineId).toSet shouldBe Set("B")
    plan.operatorStates("20").stations.find(_.stationId == 4).get.dispatchServices shouldBe
      List(RailServiceKey("B", "inbound"))
  }

  it should "break length ties using distinct connected lines rather than repeated transfer stations" in {
    val plan = RailScenarioPreparation.prepare(List(
      line("A", 10, 1, 2, 3), line("B", 20, 1, 4, 5),
      line("C", 30, 2, 3), line("D", 40, 4), line("E", 50, 5)))
    plan.stationBindings("1").stationManagerId shouldBe 20L
  }

  it should "use stable line IDs for remaining ties independent of input order" in {
    val lines = List(line("B", 20, 1, 2), line("A", 10, 1, 3))
    RailScenarioPreparation.prepare(lines).stationBindings("1").stationManagerId shouldBe 10L
    RailScenarioPreparation.prepare(lines.reverse) shouldBe RailScenarioPreparation.prepare(lines)
  }

  it should "allow explicit ownership without transferring control of another operator's line" in {
    val plan = RailScenarioPreparation.prepare(List(line("A", 10, 1, 2, 3), line("B", 20, 2, 4)),
      stationManagerOverrides = Map("2" -> 20L))
    plan.stationBindings("2").stationManagerId shouldBe 20L
    plan.operatorStates("10").stations.find(_.stationId == 2).get.managesStation shouldBe false
    plan.operatorStates("20").lines shouldBe List("B")
  }

  it should "reject unknown ownership and invalid dispatch locations or directions" in {
    val lines = List(line("A", 10, 1, 2))
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(lines, stationManagerOverrides = Map("1" -> 99L))
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(lines,
      List(RailDispatchPoint(3, RailServiceKey("A", "outbound"))))
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(lines,
      List(RailDispatchPoint(1, RailServiceKey("A", "unknown"))))
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(lines ++ lines)
  }
  it should "preserve each direction's own baseline and reject conflicting dispatch definitions" in {
    val key = RailServiceKey("A", "outbound")
    val point = RailDispatchPoint(1, key, Some(30L), Some(100L))
    val plan = RailScenarioPreparation.prepare(List(line("A",10,1,2)),List(point))
    val service = plan.stationBindings("1").services.find(_.service == key).get
    service.dispatch shouldBe true
    service.intervalTicks shouldBe Some(30L)
    service.firstDepartureTick shouldBe Some(100L)
    an[IllegalArgumentException] should be thrownBy RailScenarioPreparation.prepare(
      List(line("A",10,1,2)),List(point,point.copy(intervalTicks=Some(40L))))
  }

}
