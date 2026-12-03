package org.interscity.htc.model.disruption

import org.interscity.htc.core.entity.event.data.BaseEventData

enum DisruptionCause:
  case Flood, Accident, Roadblock, Demonstration, Strike, Riot, Other

/** Times are simulation ticks; lane IDs are zero-based. An empty lane list targets the whole road. */
final case class RoadDisruption(
  id: String,
  beginTick: Long,
  endTick: Long,
  cause: DisruptionCause = DisruptionCause.Other,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Integer])
  closedLanes: List[Int] = Nil,
  closeEntry: Boolean = false,
  blockPassage: Boolean = false,
  speedFactor: Double = 1.0,
  announceClearance: Boolean = false,
  fromPositionMeters: Double = 0.0,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Double])
  toPositionMeters: Option[Double] = None,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Integer])
  affectedLanes: List[Int] = Nil,
  visibilityDistanceMeters: Double = 150.0
) {
  require(id.nonEmpty, "disruption ID must not be empty")
  require(beginTick >= 0 && endTick > beginTick, "invalid disruption interval")
  require(speedFactor.isFinite && speedFactor > 0 && speedFactor <= 1, "invalid disruption speed factor")
  require(closedLanes.distinct.size == closedLanes.size && closedLanes.forall(_ >= 0), "invalid closed lanes")
  require(fromPositionMeters.isFinite && fromPositionMeters >= 0 &&
    toPositionMeters.forall(p => p.isFinite && p > fromPositionMeters), "invalid disruption spatial interval")
  require(affectedLanes.distinct.size == affectedLanes.size && affectedLanes.forall(_ >= 0), "invalid affected lanes")
  require(visibilityDistanceMeters.isFinite && visibilityDistanceMeters >= 0, "invalid disruption visibility")
  def active(tick: Long): Boolean = beginTick <= tick && tick < endTick
}

final case class RoadConditions(entryAllowed: Boolean, movementFactor: Double, activeIds: List[String])

object RoadDisruption {
  def validate(events: List[RoadDisruption], lanes: Int): Unit = {
    require(events.map(_.id).distinct.size == events.size, "duplicate disruption ID")
    require(events.forall(e => (e.closedLanes ++ e.affectedLanes).forall(_ < lanes)), "disruption lane outside link")
  }

  def conditions(events: List[RoadDisruption], lanes: Int, tick: Long): RoadConditions = {
    val active = events.filter(_.active(tick))
    val allLanesClosed = active.flatMap(_.closedLanes).distinct.size >= lanes
    val stopped = allLanesClosed || active.exists(_.blockPassage)
    RoadConditions(!stopped && !active.exists(_.closeEntry),
      if (stopped) 0.0 else active.map(_.speedFactor).minOption.getOrElse(1.0), active.map(_.id).sorted)
  }

  def nextBoundary(events: List[RoadDisruption], tick: Long): Option[Long] =
    events.iterator.flatMap(e => Iterator(e.beginTick, e.endTick)).filter(_ > tick).minOption

  /** Integrate the actual speed history, so a restriction that cleared before a wake is still counted. */
  def progress(events: List[RoadDisruption], lanes: Int, entry: Long, now: Long): Double = {
    require(now >= entry, "traversal evaluated before entry")
    val cuts = (List(entry, now) ++ events.flatMap(e => List(e.beginTick, e.endTick))
      .filter(t => entry < t && t < now)).distinct.sorted
    cuts.sliding(2).collect { case List(a, b) => (b - a).toDouble * conditions(events, lanes, a).movementFactor }.sum
  }

  def nextEvaluation(events: List[RoadDisruption], lanes: Int, entry: Long, nominalTicks: Long, now: Long): Option[Long] = {
    val remaining = nominalTicks.toDouble - progress(events, lanes, entry, now)
    if (remaining <= 1e-9) Some(now)
    else {
      val factor = conditions(events, lanes, now).movementFactor
      val completion = if (factor > 0) Some(Math.addExact(now, math.max(1L, math.ceil(remaining / factor - 1e-9).toLong))) else None
      (completion ++ nextBoundary(events, now)).minOption
    }
  }
}

final case class DisruptionObservation(linkId: Long, observedTick: Long, entryAllowed: Boolean,
  movementFactor: Double, activeIds: List[String], clearanceTick: Option[Long] = None) extends BaseEventData

final case class DisruptionEntryDenied(requestSeq: Long, fromNode: Long, observation: DisruptionObservation) extends BaseEventData
final case class CheckDisruptedTraversal() extends BaseEventData
final case class DisruptedTraversalStatus(requestSeq: Long, ready: Boolean, nextTick: Option[Long]) extends BaseEventData
final case class MesoDisruptedTraversal(actorId: Long, shardId: String, entryTick: Long, nominalTicks: Long)

enum JourneyResponse:
  case Continue, Wait, Reroute, ReturnToOrigin, SkipActivity

final case class DisruptionPolicy(
  response: JourneyResponse = JourneyResponse.Reroute,
  reconsiderAfterTicks: Long = 60L,
  acceptableDelayTicks: Long = 30L,
  maximumWaitTicks: Long = 120L,
  minimumRerouteBenefitTicks: Long = 15L,
  rerouteCooldownTicks: Long = 60L
) {
  require(reconsiderAfterTicks > 0, "disruption reconsideration must be positive")
  require(acceptableDelayTicks >= 0 && maximumWaitTicks >= 0 && minimumRerouteBenefitTicks >= 0 && rerouteCooldownTicks >= 0,
    "disruption decision thresholds must be nonnegative")
}

final case class VehicleDisruptionObserved(vehicleId: Long, tripRequestSeq: Long, observation: DisruptionObservation)
  extends BaseEventData

final case class InterruptedJourney(vehicleId: Long, nodeId: Long, tick: Long, distance: Double, reason: String)

final case class MicroDisruptionKnowledge(actorId: Long, activeIds: List[String])
