package org.interscity.htc
package model

import org.scalatest.funsuite.AnyFunSuite

class RoadDegreeSpec extends AnyFunSuite {
  test("counts incoming and outgoing adjacencies independently and excludes internal connectors") {
    val graph = new RoadDegree(2.0, 3.0, _ => None)
    graph.observeConnection(1L, 2L)
    graph.observeConnection(1L, 2L)
    graph.observeConnection(1L, 3L)
    graph.observeConnection(3L, 1L)
    graph.observeConnection(2L, 2L)

    assert(graph.degree(1L) == DirectedDegree(1, 2))
    assert(graph.degree(2L) == DirectedDegree(1, 0))
    assert(graph.degree(3L) == DirectedDegree(1, 1))
    assert(graph.degree(4L) == DirectedDegree(0, 0))
    assert(graph.weight(1L) == 9.0)
    assert(graph.weight(2L) == 3.0)
    assert(graph.weight(4L) == 1.0)
  }
}
