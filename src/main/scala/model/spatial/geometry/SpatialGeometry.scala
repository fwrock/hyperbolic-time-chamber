package org.interscity.htc.model.spatial.geometry

final case class Point2(x: Double, y: Double) {
  require(x.isFinite && y.isFinite, "spatial coordinates must be finite metres")
  def +(other: Point2): Point2 = Point2(x + other.x, y + other.y)
  def -(other: Point2): Point2 = Point2(x - other.x, y - other.y)
  def *(scale: Double): Point2 = Point2(x * scale, y * scale)
  def distance(other: Point2): Double = math.hypot(x - other.x, y - other.y)
  def interpolate(other: Point2, fraction: Double): Point2 = this + (other - this) * fraction
}

final case class Pose2(position: Point2, headingRadians: Double = 0.0) {
  require(headingRadians.isFinite, "spatial heading must be finite radians")
}

final case class Bounds2(minX: Double, minY: Double, maxX: Double, maxY: Double) {
  require(List(minX, minY, maxX, maxY).forall(_.isFinite) && minX <= maxX && minY <= maxY,
    "invalid metric bounds")
}

final case class TimeSpan(begin: Double, end: Double) {
  require(begin.isFinite && end.isFinite && begin >= 0.0 && begin <= end && end <= 1.0,
    "invalid normalized movement interval")
}

/** Convex patches keep clipping explicit; a surface union need not itself be convex. */
final case class ConvexArea(vertices: Vector[Point2]) {
  require(vertices.size >= 3 && vertices.distinct.size == vertices.size, "a convex patch needs distinct vertices")
  private def cross(a: Point2, b: Point2): Double = a.x * b.y - a.y * b.x
  private def edges: Iterator[(Point2, Point2)] = vertices.iterator.zip((vertices.tail :+ vertices.head).iterator)
  private val signedArea = edges.map { case (a, b) => cross(a - vertices.head, b - vertices.head) }.sum / 2.0
  require(signedArea.isFinite && signedArea != 0.0, "a convex patch needs finite nonzero area")
  private val orientation = math.signum(signedArea)
  require(edges.forall { case (a, b) =>
    vertices.forall(p => orientation * cross(b - a, p - a) >= 0.0)
  }, "patch vertices must describe a convex polygon in boundary order")

  def bounds: Bounds2 = Bounds2(vertices.map(_.x).min, vertices.map(_.y).min,
    vertices.map(_.x).max, vertices.map(_.y).max)

  def contains(point: Point2, toleranceMeters: Double = 0.0): Boolean = edges.forall { case (a, b) =>
    orientation * cross(b - a, point - a) >= -toleranceMeters * a.distance(b)
  }

  def covers(other: ConvexArea, toleranceMeters: Double): Boolean = other.vertices.forall(contains(_, toleranceMeters))

  def segmentInterval(from: Point2, to: Point2, toleranceMeters: Double = 0.0): Option[TimeSpan] = {
    var low = 0.0
    var high = 1.0
    val delta = to - from
    val it = edges
    while (it.hasNext) {
      val (a, b) = it.next()
      val edge = b - a
      val value = orientation * cross(edge, from - a) + toleranceMeters * a.distance(b)
      val change = orientation * cross(edge, delta)
      if (change == 0.0) {
        if (value < 0.0) return None
      } else if (change > 0.0) low = math.max(low, -value / change)
      else high = math.min(high, -value / change)
      if (low > high) return None
    }
    Some(TimeSpan(math.max(0.0, low), math.min(1.0, high)))
  }

  private def axes: Iterator[Point2] = edges.map { case (a, b) =>
    val edge = b - a
    val length = a.distance(b)
    Point2(-edge.y / length, edge.x / length)
  }

  private def projection(axis: Point2): (Double, Double) = {
    val values = vertices.map(p => p.x * axis.x + p.y * axis.y)
    (values.min, values.max)
  }

  def overlapsInterior(other: ConvexArea, toleranceMeters: Double): Boolean =
    (axes ++ other.axes).forall { axis =>
      val (aMin, aMax) = projection(axis)
      val (bMin, bMax) = other.projection(axis)
      math.min(aMax, bMax) - math.max(aMin, bMin) > toleranceMeters
    }

  /** Exact translation in time; touching edges alone do not consume the adjacent cell. */
  def translatingInterval(other: ConvexArea, delta: Point2, toleranceMeters: Double): Option[TimeSpan] = {
    var low = 0.0
    var high = 1.0
    val it = axes ++ other.axes
    while (it.hasNext) {
      val axis = it.next()
      val (aMin, aMax) = projection(axis)
      val (bMin, bMax) = other.projection(axis)
      val speed = delta.x * axis.x + delta.y * axis.y
      if (speed == 0.0) {
        if (math.min(aMax, bMax) - math.max(aMin, bMin) <= toleranceMeters) return None
      } else {
        val first = (bMin + toleranceMeters - aMax) / speed
        val last = (bMax - toleranceMeters - aMin) / speed
        low = math.max(low, math.min(first, last))
        high = math.min(high, math.max(first, last))
        if (low > high) return None
      }
    }
    if (low > high) None else Some(TimeSpan(math.max(0.0, low), math.min(1.0, high)))
  }
}

object ConvexArea {
  def rectangle(minX: Double, minY: Double, maxX: Double, maxY: Double): ConvexArea =
    ConvexArea(Vector(Point2(minX, minY), Point2(maxX, minY), Point2(maxX, maxY), Point2(minX, maxY)))

  def vehicle(pose: Pose2, lengthMeters: Double, widthMeters: Double): ConvexArea = {
    val along = Point2(math.cos(pose.headingRadians), math.sin(pose.headingRadians)) * (lengthMeters / 2.0)
    val across = Point2(-math.sin(pose.headingRadians), math.cos(pose.headingRadians)) * (widthMeters / 2.0)
    ConvexArea(Vector(pose.position - along - across, pose.position + along - across,
      pose.position + along + across, pose.position - along + across))
  }

  def segmentCovered(from: Point2, to: Point2, patches: Iterable[ConvexArea], toleranceMeters: Double): Boolean = {
    val intervals = patches.iterator.flatMap(_.segmentInterval(from, to, toleranceMeters)).toVector.sortBy(_.begin)
    var reached = 0.0
    val length = from.distance(to)
    val fractionTolerance = if (length == 0.0) 0.0 else toleranceMeters / length
    if (intervals.isEmpty) return false
    val it = intervals.iterator
    while (it.hasNext) {
      val interval = it.next()
      if (interval.begin > reached + fractionTolerance) return false
      reached = math.max(reached, interval.end)
      if (reached >= 1.0) return true
    }
    false
  }
}
