package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2

object HarSocialPolicy {
  def neighbors(seen: SpatialObservation, replies: Vector[HarCivilSignalReply]): Vector[HarFlockNeighbor] = {
    val bodies = seen.visible.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)).key ->
      p.footprint.pose.position).toMap
    replies.filter(r => r.status == HarCivilSignalStatus.Complete && r.mode.nonEmpty && bodies.contains(r.civilian.key))
      .sortBy(_.civilian.key).flatMap(r => r.social.map(s => HarFlockNeighbor(r.civilian, bodies(r.civilian.key), s.velocity)))
  }

  def contagion(config: HarContagionConfig, seen: SpatialObservation, replies: Vector[HarCivilSignalReply],
    knownPolice: Set[String]): Vector[HarEmotionSignal] = {
    val visible = seen.visible.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)).key).toSet
    replies.filter(r => r.status == HarCivilSignalStatus.Complete && visible(r.civilian.key))
      .sortBy(_.civilian.key).flatMap { r =>
        r.social.filter(s => s.charisma.exists(ch => ch * config.receptivity > 0 && ch * config.receptivity >= config.threshold)).toVector.flatMap { s =>
          s.emotions.distinct.sortBy(e => (e.id, e.kind.toString, e.officer.map(_.key).getOrElse(""))).zipWithIndex.map { (e, i) =>
            // An unseen cause can spread affect, but cannot create a police contact or a liking relation.
            HarEmotionSignal(s"contagion:${r.civilian.id}:$i", e.kind, e.officer.filter(o => knownPolice(o.key)))
          }
        }
      }.groupBy(e => (e.kind, e.officer.map(_.key))).values.map(_.minBy(_.id)).toVector
        .sortBy(e => (e.kind.toString, e.officer.map(_.key).getOrElse("")))
  }

  def flock(origin: Point2, c: HarFlockingConfig, peers: Vector[HarFlockNeighbor]): Option[Point2] = {
    val near = peers.sortBy(_.entity.key).filter(p => origin.distance(p.position) <= c.neighborRangeMeters)
    if (near.isEmpty) return None
    val zero = Point2(0, 0)
    def unit(v: Point2): Point2 = { val n = v.distance(zero); if (n > 0) v * (1 / n) else zero }
    val separation = near.filter(p => origin.distance(p.position) < c.separationMeters).foldLeft(zero) { (sum, p) =>
      val d = origin.distance(p.position)
      if (d > 0) sum + (origin - p.position) * (1 / (d * d)) else sum
    }
    val center = near.map(_.position).foldLeft(zero)(_ + _) * (1.0 / near.size)
    val velocity = near.map(_.velocity).foldLeft(zero)(_ + _) * (1.0 / near.size)
    val scale = math.max(c.separationWeight, math.max(c.cohesionWeight, c.imitationWeight))
    val steering = unit(separation) * (c.separationWeight / scale) + unit(center - origin) * (c.cohesionWeight / scale) +
      unit(velocity) * (c.imitationWeight / scale)
    val norm = steering.distance(zero)
    Option.when(norm > 1e-12)(origin + steering * (c.speedMetersPerSecond / norm))
  }
}
