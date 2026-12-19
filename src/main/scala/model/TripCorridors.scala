package org.interscity.htc
package model

import core.entity.state.SpatialPosition
import model.spatial.geometry.Point2

import scala.collection.mutable

private[model] final class TripCorridors(radius: Double, factor: Double) {
  private type Cell = (Long, Long)
  private type Window = Option[Long]
  private case class Segment(start: Point2, end: Point2) {
    val delta: Point2 = end - start
  }

  private val nodes = mutable.LongMap.empty[SpatialPosition]
  private val roads = mutable.LongMap.empty[(Long, Long)]
  private val demand = mutable.Map.empty[(Long, Long), mutable.Map[Window, Int]]

  def observeNode(id: Long, position: SpatialPosition): Unit = {
    require(position.x >= -180.0 && position.x <= 180.0 && math.abs(position.y) <= 90.0,
      "CONK corridor expects longitude and latitude in degrees")
    nodes(id) = position
  }

  def observeRoad(id: Long, from: Long, to: Long): Unit = roads(id) = from -> to

  def observeTrip(from: Long, to: Long, window: Window): Unit = {
    val trips = demand.getOrElseUpdate(from -> to, mutable.Map.empty)
    trips(window) = trips.getOrElse(window, 0) + 1
  }

  def weight(id: Long): Double = factor * peaks.getOrElse(id, 0.0)

  private lazy val peaks: Map[Long, Double] = {
    if (nodes.isEmpty || demand.isEmpty || factor == 0.0) Map.empty
    else {
      val reference = nodes.minBy(_._1)._2
      val longitudeScale = 111320.0 * math.cos(math.toRadians(reference.y))
      val points = nodes.iterator.map { case (id, position) =>
        id -> Point2(Math.IEEEremainder(position.x - reference.x, 360.0) * longitudeScale,
          (position.y - reference.y) * 111320.0)
      }.toMap
      val geometry = mutable.LongMap.from(points.iterator.map { case (id, point) => id -> Segment(point, point) })
      roads.foreach { case (id, (from, to)) =>
        for (start <- points.get(from); end <- points.get(to)) geometry(id) = Segment(start, end)
      }

      val index = mutable.Map.empty[Cell, mutable.Set[Long]]
      geometry.foreach { case (id, segment) =>
        cells(segment).foreach(cell => index.getOrElseUpdate(cell, mutable.Set.empty) += id)
      }

      val workloads = mutable.LongMap.empty[mutable.Map[Window, Double]]
      demand.toVector.sortBy(_._1).foreach { case ((from, to), trips) =>
        for (start <- points.get(from); end <- points.get(to)) {
          val corridor = Segment(start, end)
          val candidates = mutable.Set.empty[Long]
          // Samples are at most half a cell apart, so a nearby pair of segments lies within two cells.
          cells(corridor).foreach { case (x, y) =>
            for (dx <- -2 to 2; dy <- -2 to 2) index.get((x + dx, y + dy)).foreach(candidates ++= _)
          }
          candidates -= from
          candidates -= to
          candidates.foreach { id =>
            val proximity = 1.0 - distance(corridor, geometry(id)) / radius
            if (proximity > 0.0) {
              val windows = workloads.getOrElseUpdate(id, mutable.Map.empty)
              trips.foreach { case (window, count) =>
                windows(window) = windows.getOrElse(window, 0.0) + proximity * count
              }
            }
          }
        }
      }
      workloads.iterator.map { case (id, windows) =>
        val peak = windows.iterator.collect { case (Some(_), value) => value }.maxOption.getOrElse(0.0)
        id -> (peak + windows.getOrElse(None, 0.0))
      }.toMap
    }
  }

  private def cells(segment: Segment): Set[Cell] = {
    val steps = math.max(1.0, math.ceil(segment.start.distance(segment.end) / (radius / 2.0)))
    require(steps < Int.MaxValue, "CONK corridor radius is too small for the scenario extent")
    val count = steps.toInt
    (0 to count).iterator.map { i =>
      val point = segment.start + segment.delta * (i.toDouble / count)
      math.floor(point.x / radius).toLong -> math.floor(point.y / radius).toLong
    }.toSet
  }

  private def cross(a: Point2, b: Point2): Double = a.x * b.y - a.y * b.x
  private def dot(a: Point2, b: Point2): Double = a.x * b.x + a.y * b.y

  private def pointDistance(point: Point2, segment: Segment): Double = {
    val lengthSquared = dot(segment.delta, segment.delta)
    val t = if (lengthSquared == 0.0) 0.0 else
      math.max(0.0, math.min(1.0, dot(point - segment.start, segment.delta) / lengthSquared))
    point.distance(segment.start + segment.delta * t)
  }

  private def distance(a: Segment, b: Segment): Double = {
    val denominator = cross(a.delta, b.delta)
    if (denominator != 0.0) {
      val offset = b.start - a.start
      val t = cross(offset, b.delta) / denominator
      val u = cross(offset, a.delta) / denominator
      if (t >= 0.0 && t <= 1.0 && u >= 0.0 && u <= 1.0) return 0.0
    }
    math.min(math.min(pointDistance(a.start, b), pointDistance(a.end, b)),
      math.min(pointDistance(b.start, a), pointDistance(b.end, a)))
  }
}
