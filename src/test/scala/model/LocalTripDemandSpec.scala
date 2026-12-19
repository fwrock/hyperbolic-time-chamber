package org.interscity.htc
package model

import org.scalatest.funsuite.AnyFunSuite

class LocalTripDemandSpec extends AnyFunSuite {
  test("shares departures and arrivals by direction and keeps idle links at the floor") {
    val demand = new LocalTripDemand(100L, 2.0, (_, _, _) => ())
    demand.observeActivities(Iterator(1L -> Some(20L), 2L -> None))
    demand.observeRoad(11L, 1L, 2L, micro = true)
    demand.observeRoad(12L, 1L, 3L, micro = false)
    demand.observeRoad(13L, 3L, 2L, micro = false)
    demand.observeRoad(14L, 2L, 1L, micro = true)
    assert(demand.weight(1L) == 2.0)
    assert(demand.weight(2L) == 2.0)
    assert(demand.weight(11L) == 3.0)
    assert(demand.weight(12L) == 1.5)
    assert(demand.weight(13L) == 1.5)
    assert(demand.weight(14L) == 1.0)
    assert(demand.weight(99L) == 1.0)
  }

  test("uses a common peak window for both endpoints and adds untimed trips") {
    val demand = new LocalTripDemand(100L, 1.0, (_, _, _) => ())
    demand.observeRoad(10L, 1L, 2L, micro = false)
    demand.observeActivities(Iterator(1L -> Some(20L), 3L -> None))
    demand.observeActivities(Iterator(4L -> Some(120L), 2L -> None))
    demand.observeActivities(Iterator(1L -> None, 3L -> None))
    demand.observeActivities(Iterator(1L -> Some(20L), 1L -> None))
    assert(demand.weight(10L) == 3.0)
    assert(demand.weight(1L) == 3.0)
  }
}
