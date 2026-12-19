package org.interscity.htc
package core.modelbinding

import core.entity.state.BaseState

final case class CorridorParameters(radiusMeters: Double, factor: Double) {
  require(radiusMeters.isFinite && radiusMeters >= 1.0, "CONK corridor radius must be at least one metre")
  require(factor.isFinite && factor >= 0.0, "CONK corridor factor must be finite and nonnegative")
}

trait InitialWorkloadEstimator {
  def observe(entityId: Long, state: BaseState): Unit
  def weight(entityId: Long): Double
}

object InitialWorkloadEstimator {
  def combine(first: InitialWorkloadEstimator, others: InitialWorkloadEstimator*): InitialWorkloadEstimator =
    new InitialWorkloadEstimator {
      def observe(entityId: Long, state: BaseState): Unit = {
        first.observe(entityId, state)
        others.foreach(_.observe(entityId, state))
      }

      def weight(entityId: Long): Double =
        others.foldLeft(first.weight(entityId))((weight, estimator) => weight + (estimator.weight(entityId) - 1.0))
    }
}
