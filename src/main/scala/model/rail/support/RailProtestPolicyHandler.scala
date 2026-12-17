package org.interscity.htc.model.rail.support

import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.{RailProtestDecision, RailProtestObservation}
import org.interscity.htc.model.rail.entity.event.data.SetStationRestriction
import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause

final class RailProtestPolicyHandler(
  stateFn: () => RailServiceManagerState,
  setStateFn: RailServiceManagerState => Unit,
  readFn: Long => Option[RailProtestObservation],
  sendFn: (Long, SetStationRestriction) => Unit,
  reportFn: (Map[String, Any], String) => Unit
) {
  def evaluate(tick: Long): Unit = stateFn().protestPolicies.sortBy(_.stationId).foreach { policy =>
    val s = stateFn()
    if (s.registeredStations.get(policy.stationId.toString).exists(_.managesStation)) {
      val observations = policy.linkIds.map(readFn)
      val known = observations.forall(_.exists(_.observedTick <= tick))
      if (known) {
        val total = observations.flatten.foldLeft(0L)((sum, o) => Math.addExact(sum, o.count.toLong))
        val closed = total >= policy.threshold
        val previous = s.protestDecisions.get(policy.stationId.toString)
        if (previous.exists(_.closed != closed) || (previous.isEmpty && closed)) {
          val revision = Math.addExact(previous.map(_.revision).getOrElse(0L), 1L)
          val decision = RailProtestDecision(closed, revision, total, tick)
          setStateFn(s.copy(protestDecisions = s.protestDecisions.updated(policy.stationId.toString, decision)))
          sendFn(policy.stationId, SetStationRestriction(RailRestrictionCause.Protest, revision, closed))
        }
        reportFn(Map("station_id" -> policy.stationId, "tick" -> tick, "protest_count" -> total,
          "threshold" -> policy.threshold, "closed" -> closed), "rail_protest_evaluation")
      } else reportFn(Map("station_id" -> policy.stationId, "tick" -> tick,
        "missing_links" -> observations.count(_.isEmpty)), "rail_protest_observation_incomplete")
    }
  }
}
