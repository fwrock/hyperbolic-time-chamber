package org.interscity.htc
package model.hybrid.support.person

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class PersonTripStartedReportSpec extends AnyFlatSpec with Matchers {

  private def capture(call: PersonMetricsReporter => Unit): (Map[String, Any], String) = {
    var out: Option[(Map[String, Any], String)] = None
    call(new PersonMetricsReporter("7", (data, label) => out = Some((data, label)), _ => ()))
    out.get
  }

  "person_trip_started" should "carry origin_node and destination_node when known" in {
    val (data, label) = capture(_.reportTripStarted("t1", "car", 100L, Some(1L), Some(4L)))
    label shouldBe "person_trip_started"
    data("origin_node") shouldBe 1L
    data("destination_node") shouldBe 4L
    data("trip_id") shouldBe "t1"
  }

  it should "carry vehicle_id only for a vehicle-driven leg" in {
    val (withVehicle, _) = capture(_.reportTripStarted("t1", "car", 100L, vehicleId = Some(13L)))
    withVehicle("vehicle_id") shouldBe 13L
    val (without, _) = capture(_.reportTripStarted("t2", "walk", 100L))
    without.keySet should not contain "vehicle_id"
  }

  it should "carry leg_destination_node and transit_line for a transit leg" in {
    val (data, _) = capture(_.reportTripStarted("t1", "bus", 100L, legDestinationNode = Some(9L), transitLine = Some("L42")))
    data("leg_destination_node") shouldBe 9L
    data("transit_line") shouldBe "L42"
  }

  it should "omit the node fields when unknown, keeping the old payload unchanged" in {
    val (data, _) = capture(_.reportTripStarted("t1", "car", 100L))
    data.keySet should not contain "origin_node"
    data.keySet should not contain "destination_node"
    data.keySet should not contain "leg_destination_node"
    data.keySet should not contain "transit_line"
    data("disruption_metrics_version") shouldBe 1
  }
}
