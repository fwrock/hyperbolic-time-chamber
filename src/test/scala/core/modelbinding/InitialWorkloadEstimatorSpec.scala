package org.interscity.htc
package core.modelbinding

import core.entity.state.{ BaseState, DefaultState }
import org.scalatest.funsuite.AnyFunSuite

class InitialWorkloadEstimatorSpec extends AnyFunSuite {
  test("combines each contribution above a single unit floor after observing the same state") {
    class Component(contribution: Double) extends InitialWorkloadEstimator {
      private var observations = Map.empty[Long, BaseState]

      def observe(entityId: Long, state: BaseState): Unit =
        observations = observations.updated(entityId, state)

      def weight(entityId: Long): Double =
        if (observations.get(entityId).contains(DefaultState(42L))) 1.0 + contribution else 1.0
    }

    val combined = InitialWorkloadEstimator.combine(new Component(2.0), new Component(3.0), new Component(5.0))
    combined.observe(1L, DefaultState(42L))
    assert(combined.weight(1L) == 11.0)
    assert(combined.weight(2L) == 1.0)
  }
}
