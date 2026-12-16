package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.behavior.lemos.*
import org.interscity.htc.model.civil.entity.state.*

object LemosPopulation {
  def snapshot(state: CivilEnvironmentState, tick: Long): LemosPopulationSnapshot =
    state.lemosGlobalSnapshot.filter(_.tick == tick).getOrElse {
      val counts = state.members.valuesIterator.flatMap(_.find(_.tick < tick))
        .filter(_.behavior == CivilBehaviorKind.Lemos2015).foldLeft(LemosCounts())((sum, p) => sum.add(p.status))
      LemosPopulationSnapshot(tick, counts, if (counts.total > 0) Some(counts) else state.lemosGlobalSnapshot.flatMap(_.lastNonempty))
    }

  def observe(state: CivilEnvironmentState, observer: String, node: Long, tick: Long,
    visibleEntities: Option[Vector[CivilEntityRef]], global: LemosPopulationSnapshot): LemosObservation = {
    val ids = visibleEntities.map(_.map(_.key).toSet)
    val nodes = state.neighborhoods.get(node.toString).fold(Set.empty[Long])(_.nodes.toSet) + node
    val others = state.members.iterator.filterNot(_._1 == observer).flatMap { case (key, history) =>
      history.find(_.tick < tick).filter(p => p.behavior == CivilBehaviorKind.Lemos2015 && p.stationary &&
        ids.fold(nodes(p.nodeId))(_(key)))
    }.foldLeft(LemosCounts())((sum, p) => sum.add(p.status))
    LemosObservation(others, global.counts, global.lastNonempty)
  }
}
