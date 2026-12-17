package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.configuration.RailRoadLink
import scala.collection.mutable

object RailStationCatchment {
  def links(accesses: List[Long], radius: Double, roads: List[RailRoadLink]): List[Long] = {
    require(radius.isFinite && radius >= 0 && accesses.nonEmpty, "invalid catchment search")
    require(roads.map(_.id).distinct.size == roads.size, "duplicate catchment road ID")
    val walkable = roads.filter(_.pedestrianAccess)
    val neighbors = walkable.flatMap(r => List(r.from -> (r.to, r), r.to -> (r.from, r))).groupMap(_._1)(_._2)
    val distance = mutable.Map.empty[Long, Double]
    val queue = mutable.PriorityQueue.empty[(Double, Long)](Ordering.by[(Double, Long), Double](-_._1))
    accesses.distinct.foreach { node => distance(node) = 0; queue.enqueue((0, node)) }
    val found = mutable.Set.empty[Long]
    while (queue.nonEmpty) {
      val (cost, node) = queue.dequeue()
      if (cost <= radius && distance.get(node).contains(cost)) {
        neighbors.getOrElse(node, Nil).foreach { case (next, road) =>
          found += road.id
          val candidate = cost + road.lengthMeters
          if (candidate <= radius && candidate < distance.getOrElse(next, Double.PositiveInfinity)) {
            distance(next) = candidate
            queue.enqueue((candidate, next))
          }
        }
      }
    }
    found.toList.sorted
  }
}
