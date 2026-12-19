package org.interscity.htc
package core.actor.manager.loadbalance.spatial

import core.entity.control.loadbalance.SpatialBounds
import ConkPartitioner.Workload
import org.scalatest.funsuite.AnyFunSuite

class ConkPartitionerSpec extends AnyFunSuite {
  private val bounds = SpatialBounds(0, 0, 1, 1)

  test("a single process keeps the root as its only leaf") {
    val plan = ConkPartitioner.partition(bounds, Seq(Workload(0.2, 0.8, 25)), 1, 8, 0)
    assert(plan.loads == Vector(25))
    assert(plan.leaves.map(_.shardId) == Vector("conk-0-0"))
    assert(plan.meetsTolerance)
  }

  test("ordered Hilbert quadrants allow a balanced initial cut across actor weights") {
    val points = Seq(Workload(0.25, 0.25, 4), Workload(0.25, 0.75, 1),
      Workload(0.75, 0.75, 2), Workload(0.75, 0.25, 3))
    val plan = ConkPartitioner.partition(bounds, points, 2, 8, 0)
    assert(plan.loads == Vector(5, 5))
    assert(plan.leaves.size == 4)
    assert(points.map(point => plan.leafAt(point.x, point.y).partition) == Seq(0, 0, 1, 1))
    assert(plan == ConkPartitioner.partition(bounds, points.reverse, 2, 8, 0))
  }

  test("only the leaf obstructing the cut is refined beyond the first level") {
    val points = Seq(Workload(0.125, 0.125, 5), Workload(0.375, 0.125, 1),
      Workload(0.75, 0.75, 4))
    val plan = ConkPartitioner.partition(bounds, points, 2, 8, 0)
    assert(plan.loads == Vector(5, 5))
    assert(plan.leaves.count(_.depth == 1) == 3)
    assert(plan.leaves.count(_.depth == 2) == 4)
  }

  test("successive Hilbert leaves share an edge across quadrant boundaries") {
    val grid = for (x <- 0 until 4; y <- 0 until 4) yield (x, y)
    def center(cell: Int): Double = (cell + 0.5) / 4
    val points = grid.map { case (x, y) => Workload(center(x), center(y), 1) }
    val plan = ConkPartitioner.partition(bounds, points, 16, 2, 0)
    val order = grid.sortBy { case (x, y) => plan.leafAt(center(x), center(y)).prefix }
    assert(plan.loads == Vector.fill(16)(1))
    assert(order.zip(order.tail).forall { case ((x1, y1), (x2, y2)) =>
      math.abs(x1 - x2) + math.abs(y1 - y2) == 1
    })
  }

  test("an indivisible hot cell reports the residual imbalance") {
    val points = Seq(Workload(0, 0, 8), Workload(0, 0, 1), Workload(1, 1, 1))
    val plan = ConkPartitioner.partition(bounds, points, 2, 31, 0.1)
    assert(plan.loads == Vector(9, 1))
    assert(plan.leaves.size == 4)
    assert(plan.imbalance == 1.8)
    assert(!plan.meetsTolerance)
  }

  test("the depth limit preserves a valid plan even when the tolerance is unreachable") {
    val plan = ConkPartitioner.partition(bounds, Seq(Workload(0, 0, 1), Workload(1, 1, 1)), 4, 0, 0)
    assert(plan.loads == Vector(2, 0, 0, 0))
    assert(!plan.meetsTolerance)
  }

  test("the chain partition minimizes peak load over the retained leaves") {
    val points = Seq(Workload(0.25, 0.25, 2), Workload(0.25, 0.75, 3),
      Workload(0.75, 0.75, 3), Workload(0.75, 0.25, 2))
    val plan = ConkPartitioner.partition(bounds, points, 3, 1, 0)
    assert(plan.loads.max == 5)
    assert(plan.loads.count(_ > 0) == 3)
  }

  test("empty space is locatable and invalid samples are rejected") {
    val plan = ConkPartitioner.partition(bounds, Seq.empty, 3, 8, 0)
    assert(plan.loads == Vector(0, 0, 0))
    assert(plan.leafAt(1, 1) == plan.leaves.head)
    assert(plan.meetsTolerance)
    intercept[IllegalArgumentException] {
      ConkPartitioner.partition(bounds, Seq(Workload(-1, 0, 1)), 1, 8, 0)
    }
    intercept[IllegalArgumentException] {
      ConkPartitioner.partition(bounds, Seq(Workload(0, 0, Double.NaN)), 1, 8, 0)
    }
  }
}
