package org.interscity.htc
package model

import core.entity.state.{ BaseState, SpatialNodeState }
import core.modelbinding.{ CorridorParameters, InitialWorkloadEstimator }
import scala.collection.mutable

final class LocalTripDemand(windowTicks: Long, microFactor: Double,
  collect: (LocalTripDemand, Long, BaseState) => Unit,
  corridorParameters: Option[CorridorParameters] = None) extends InitialWorkloadEstimator {
  private case class Counts(departures: Int = 0, arrivals: Int = 0)
  private case class Road(from: Long, to: Long, micro: Boolean)

  private val demand = mutable.LongMap.empty[mutable.Map[Option[Long], Counts]]
  private val roads = mutable.LongMap.empty[Road]
  private val incoming = mutable.LongMap.empty[Int]
  private val outgoing = mutable.LongMap.empty[Int]
  private val corridors = corridorParameters.map(p => new TripCorridors(p.radiusMeters, p.factor))

  def observe(entityId: Long, state: BaseState): Unit = {
    state match {
      case node: SpatialNodeState =>
        corridors.foreach(c => node.nodeSpatialPosition.foreach(c.observeNode(entityId, _)))
      case _ => ()
    }
    collect(this, entityId, state)
  }

  def observeRoad(id: Long, from: Long, to: Long, micro: Boolean): Unit = {
    roads(id) = Road(from, to, micro)
    outgoing(from) = outgoing.getOrElse(from, 0) + 1
    incoming(to) = incoming.getOrElse(to, 0) + 1
    corridors.foreach(_.observeRoad(id, from, to))
  }

  def observeActivities(activities: Iterator[(Long, Option[Long])]): Unit =
    activities.sliding(2).foreach {
      case Seq((origin, departureTick), (destination, _)) if origin != destination =>
        // The arrival uses the departure window because the travel duration is unknown at startup.
        val window = departureTick.map(tick => Math.floorDiv(tick, windowTicks))
        update(origin, window)(counts => counts.copy(departures = counts.departures + 1))
        update(destination, window)(counts => counts.copy(arrivals = counts.arrivals + 1))
        corridors.foreach(_.observeTrip(origin, destination, window))
      case _ => ()
    }

  private def update(node: Long, window: Option[Long])(add: Counts => Counts): Unit = {
    val windows = demand.getOrElseUpdate(node, mutable.Map.empty)
    windows(window) = add(windows.getOrElse(window, Counts()))
  }

  private def activity(node: Long): collection.Map[Option[Long], Counts] =
    demand.getOrElse(node, Map.empty)

  def weight(entityId: Long): Double = {
    val corridor = corridors.fold(0.0)(_.weight(entityId))
    roads.get(entityId) match {
      case Some(road) =>
        val departures = activity(road.from)
        val arrivals = activity(road.to)
        def traffic(window: Option[Long]): Double =
          departures.get(window).fold(0.0)(_.departures.toDouble / outgoing(road.from)) +
            arrivals.get(window).fold(0.0)(_.arrivals.toDouble / incoming(road.to))
        val peak = (departures.keySet ++ arrivals.keySet).iterator.filter(_.nonEmpty)
          .map(traffic).maxOption.getOrElse(0.0)
        1.0 + (peak + traffic(None) + corridor) * (if (road.micro) microFactor else 1.0)
      case None =>
        val windows = activity(entityId)
        val peak = windows.iterator.collect { case (Some(_), counts) =>
          counts.departures.toDouble + counts.arrivals
        }.maxOption.getOrElse(0.0)
        1.0 + peak + windows.get(None).fold(0.0)(c => c.departures.toDouble + c.arrivals) + corridor
    }
  }
}
