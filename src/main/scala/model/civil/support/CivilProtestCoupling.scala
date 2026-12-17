package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.rail.entity.event.data.SetLinkProtestCount

final class CivilProtestCoupling(
  stateFn: () => CivilEnvironmentState,
  setStateFn: CivilEnvironmentState => Unit,
  sendFn: (Long, SetLinkProtestCount) => Unit
) {
  def onTick(now: Long): Option[Long] = stateFn().protestCoupling.flatMap { config =>
    val due = stateFn().protestNextTick.getOrElse(config.beginTick)
    if (now >= due && now >= config.beginTick) config.links.foreach { link =>
      val s = stateFn()
      val nodes = link.nodeIds.toSet
      val count = if (now >= config.endTick) 0 else s.members.iterator.count { case (member, history) =>
        !s.custody.get(member).exists(_.beganTick < now) && history.find(_.tick < now).exists(p =>
          nodes(p.nodeId) && p.stationary && p.phase == ParticipationPhase.Present && p.status == CivilStatus.Active)
      }
      val old = s.protestPublications.get(link.linkId.toString)
      if (old.forall(_.count != count)) {
        val publication = CivilProtestPublication(count, Math.addExact(old.map(_.revision).getOrElse(0L), 1L))
        setStateFn(s.copy(protestPublications = s.protestPublications.updated(link.linkId.toString, publication)))
        sendFn(link.linkId, SetLinkProtestCount(publication.revision, publication.count))
      }
    }
    val next = if (now < due) Some(due)
      else if (now < config.endTick) Some(now + math.min(config.intervalTicks, config.endTick - now))
      else None
    setStateFn(stateFn().copy(protestNextTick = next))
    next
  }
}
