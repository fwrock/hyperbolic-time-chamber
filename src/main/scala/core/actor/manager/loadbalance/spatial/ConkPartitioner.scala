package org.interscity.htc
package core.actor.manager.loadbalance.spatial

import core.entity.control.loadbalance.SpatialBounds

/** Cut-Oriented Nested K-Partitioning over a fixed spatial snapshot. */
object ConkPartitioner {
  case class Workload(x: Double, y: Double, weight: Double)

  case class Leaf(prefix: Long, depth: Int, weight: Double, partition: Int) {
    def shardId: String = s"conk-$depth-$prefix"
  }

  case class Plan(bounds: SpatialBounds, maxDepth: Int, leaves: Vector[Leaf],
    loads: Vector[Double], idealLoad: Double, tolerance: Double) {
    def imbalance: Double = if (idealLoad == 0.0) 1.0 else loads.max / idealLoad
    def meetsTolerance: Boolean = imbalance <= 1.0 + tolerance

    def leafAt(x: Double, y: Double): Leaf = {
      val index = hilbertIndex(bounds, maxDepth, x, y)
      val next = leaves.searchByStart(index, maxDepth)
      leaves(next)
    }
  }

  private case class Indexed(index: Long, weight: Double)
  private case class Cell(prefix: Long, depth: Int, from: Int, until: Int, weight: Double)

  def partition(bounds: SpatialBounds, workload: IterableOnce[Workload], partitionCount: Int,
    maxDepth: Int, tolerance: Double): Plan = {
    require(partitionCount > 0, "CONK requires at least one partition")
    require(maxDepth >= 0 && maxDepth <= 31, "CONK depth must be between 0 and 31")
    require(tolerance.isFinite && tolerance >= 0.0, "CONK tolerance must be finite and nonnegative")
    require(bounds.width.isFinite && bounds.height.isFinite && bounds.width > 0.0 &&
      bounds.height > 0.0, "CONK bounds must have finite positive dimensions")

    val points = workload.iterator.map { point =>
      require(point.weight.isFinite && point.weight >= 0.0, "CONK weight must be finite and nonnegative")
      Indexed(hilbertIndex(bounds, maxDepth, point.x, point.y), point.weight)
    }.filter(_.weight > 0.0).toVector.sortBy(point => (point.index, point.weight))
    val total = points.iterator.map(_.weight).sum
    require(total.isFinite, "CONK total workload must be finite")
    val ideal = total / partitionCount
    require(total == 0.0 || ideal > 0.0, "CONK ideal workload underflowed")
    val limit = ideal * (1.0 + tolerance)

    def split(cell: Cell): Vector[Cell] = {
      val depth = cell.depth + 1
      val shift = 2 * (maxDepth - depth)
      var from = cell.from
      Vector.tabulate(4) { digit =>
        val prefix = cell.prefix * 4 + digit
        val start = from
        var weight = 0.0
        while (from < cell.until && (points(from).index >>> shift) == prefix) {
          weight += points(from).weight
          from += 1
        }
        Cell(prefix, depth, start, from, weight)
      }
    }

    var cells = Vector(Cell(0L, 0, 0, points.size, total))
    var refining = true
    while (refining && groupCount(cells, limit, partitionCount) > partitionCount) {
      var before = 0.0
      var cut = 1
      refining = false
      cells = cells.flatMap { cell =>
        val after = before + cell.weight
        while (cut < partitionCount && cut * ideal <= before) cut += 1
        val crossesCut = cut < partitionCount && cut * ideal < after
        before = after
        val separable = cell.until - cell.from > 1 &&
          points(cell.from).index != points(cell.until - 1).index
        if (crossesCut && separable && cell.depth < maxDepth) {
          refining = true
          split(cell)
        } else Vector(cell)
      }
    }

    val capacity = minimumCapacity(cells, partitionCount)
    val cuts = collection.mutable.Set.empty[Int]
    var load = 0.0
    cells.iterator.zipWithIndex.foreach { case (cell, offset) =>
      if (load + cell.weight > capacity) {
        cuts += offset
        load = 0.0
      }
      load += cell.weight
    }

    // Greedy packing can use fewer processes than available even with enough occupied leaves.
    val occupied = cells.indices.filter(cells(_).weight > 0.0)
    val extra = math.min(partitionCount, occupied.size) - 1 - cuts.size
    cuts ++= occupied.iterator.drop(1).filterNot(cuts.contains).take(extra).toVector

    val loads = Array.fill(partitionCount)(0.0)
    var owner = 0
    val leaves = cells.zipWithIndex.map { case (cell, offset) =>
      if (cuts.contains(offset)) owner += 1
      loads(owner) += cell.weight
      Leaf(cell.prefix, cell.depth, cell.weight, owner)
    }
    Plan(bounds, maxDepth, leaves, loads.toVector, ideal, tolerance)
  }

  // For a capacity, maximal fitting prefixes minimize the number of contiguous groups.
  private def groupCount(cells: Vector[Cell], capacity: Double, maximum: Int): Long = {
    var groups = 1L
    var load = 0.0
    val iter = cells.iterator
    while (iter.hasNext && groups <= maximum) {
      val weight = iter.next().weight
      if (weight > capacity) return maximum.toLong + 1L
      if (load + weight > capacity) {
        groups += 1L
        load = 0.0
      }
      load += weight
    }
    groups
  }

  private def minimumCapacity(cells: Vector[Cell], partitions: Int): Double = {
    var low = cells.iterator.map(_.weight).max
    if (groupCount(cells, low, partitions) <= partitions) return low
    var high = cells.iterator.map(_.weight).sum
    if (groupCount(cells, high, partitions) > partitions) high = Math.nextUp(high)
    var steps = 0
    while (steps < 64 && Math.nextUp(low) < high) {
      val middle = low + (high - low) / 2.0
      if (groupCount(cells, middle, partitions) <= partitions) high = middle
      else low = middle
      steps += 1
    }
    high
  }

  private def hilbertIndex(bounds: SpatialBounds, depth: Int, x: Double, y: Double): Long = {
    require(bounds.contains(x, y), s"CONK position ($x,$y) is outside the spatial bounds")
    val side = 1L << depth
    var column = math.min(side - 1, (((x - bounds.minX) / bounds.width) * side).toLong)
    var row = math.min(side - 1, (((y - bounds.minY) / bounds.height) * side).toLong)
    var scale = side >>> 1
    var index = 0L
    while (scale != 0L) {
      val rx = if ((column & scale) == 0) 0L else 1L
      val ry = if ((row & scale) == 0) 0L else 1L
      index += scale * scale * ((3L * rx) ^ ry)
      if (ry == 0) {
        if (rx == 1) {
          column = scale - 1 - column
          row = scale - 1 - row
        }
        val swap = column
        column = row
        row = swap
      }
      scale >>>= 1
    }
    index
  }

  extension (leaves: Vector[Leaf])
    private def searchByStart(index: Long, maxDepth: Int): Int = {
      var left = 0
      var right = leaves.size
      while (left + 1 < right) {
        val middle = left + (right - left) / 2
        val leaf = leaves(middle)
        val start = leaf.prefix << (2 * (maxDepth - leaf.depth))
        if (start <= index) left = middle else right = middle
      }
      left
    }
}
