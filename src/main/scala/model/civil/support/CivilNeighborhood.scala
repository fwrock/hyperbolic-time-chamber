package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.entity.state.*

object CivilNeighborhood {
  def updated(state: CivilEnvironmentState, member: String, presence: CivilPresence): CivilEnvironmentState = {
    val previous = state.members.getOrElse(member, Nil)
    require(previous.forall(_.tick <= presence.tick), "civil presence update requires chronological dispatch")
    // Keep the previous tick as well: queries exclude all same-tick publications, independent of delivery order.
    val history = (presence :: previous.filterNot(_.tick == presence.tick)).take(2)
    state.copy(members = state.members.updated(member, history))
  }

  def observe(state: CivilEnvironmentState, observer: String, nodeId: Long, tick: Long,
    visibleEntities: Option[Vector[CivilEntityRef]] = None): CivilNeighborhoodObservation = {
    val visible = state.neighborhoods.get(nodeId.toString).fold(Set.empty[Long])(_.nodes.toSet) + nodeId
    val spatial = visibleEntities.map(_.map(_.key).toSet)
    val active = state.members.iterator.filterNot(_._1 == observer).count { case (key, history) =>
      history.find(_.tick < tick).exists(p => p.stationary && p.status == CivilStatus.Active &&
        spatial.fold(visible(p.nodeId))(_(key)))
    }
    val deployed = (if (spatial.nonEmpty) Iterator.empty else state.policeDeployments.iterator)
      .filter(p => visible(p.nodeId) && p.beginTick <= tick && tick < p.endTick)
      .foldLeft(0)((count, deployment) => Math.addExact(count, deployment.count))
    val mobile = state.policeMembers.iterator.count { case (key, history) => history.find(_.tick < tick)
      .exists(p => p.stationary && p.status != CivilStatus.Fighting && spatial.fold(visible(p.nodeId))(_(key))) }
    val police = Math.addExact(deployed, mobile)
    val legitimacy = state.legitimacyChanges.filter(_.tick <= tick).maxByOption(_.tick)
      .fold(state.legitimacy)(_.value)
    CivilNeighborhoodObservation(tick, nodeId, active, police, legitimacy)
  }
}
