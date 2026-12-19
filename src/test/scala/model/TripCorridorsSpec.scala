package org.interscity.htc
package model

import core.entity.state.SpatialPosition
import org.scalatest.funsuite.AnyFunSuite

class TripCorridorsSpec extends AnyFunSuite {
  private def addNode(corridor: TripCorridors, id: Long, xMeters: Double, yMeters: Double): Unit =
    corridor.observeNode(id, SpatialPosition(xMeters / 111320.0, yMeters / 111320.0))

  test("weights nearby entities once per trip and detects links crossing the corridor") {
    val corridor = new TripCorridors(100.0, 1.0)
    addNode(corridor, 1L, 0.0, 0.0)
    addNode(corridor, 2L, 400.0, 0.0)
    addNode(corridor, 3L, 200.0, 0.0)
    addNode(corridor, 4L, 200.0, 50.0)
    addNode(corridor, 5L, 200.0, 150.0)
    addNode(corridor, 6L, 550.0, 0.0)
    addNode(corridor, 7L, 200.0, -150.0)
    corridor.observeRoad(100L, 5L, 7L)
    corridor.observeTrip(1L, 2L, Some(0L))
    corridor.observeTrip(1L, 2L, Some(0L))
    corridor.observeTrip(1L, 2L, Some(1L))

    assert(corridor.weight(3L) == 2.0)
    assert(math.abs(corridor.weight(4L) - 1.0) < 1e-10)
    assert(corridor.weight(100L) == 2.0)
    Seq(1L, 2L, 5L, 6L, 7L).foreach(id => assert(corridor.weight(id) == 0.0))
  }

  test("combines overlapping trips in the same window and adds untimed demand") {
    val corridor = new TripCorridors(100.0, 2.0)
    addNode(corridor, 1L, 0.0, 0.0)
    addNode(corridor, 2L, 400.0, 0.0)
    addNode(corridor, 3L, 250.0, 0.0)
    addNode(corridor, 4L, 100.0, 0.0)
    addNode(corridor, 5L, 350.0, 0.0)
    corridor.observeTrip(1L, 2L, Some(0L))
    corridor.observeTrip(4L, 5L, Some(0L))
    corridor.observeTrip(4L, 5L, Some(1L))
    corridor.observeTrip(4L, 5L, None)

    assert(corridor.weight(3L) == 6.0)
  }
}
