package org.interscity.htc
package model

import core.entity.state.BaseState
import core.modelbinding.InitialWorkloadEstimator
import scala.collection.mutable

final case class DirectedDegree(incoming: Int, outgoing: Int)

final class RoadDegree(incomingFactor: Double, outgoingFactor: Double,
  endpoints: BaseState => Option[(Long, Long)]) extends InitialWorkloadEstimator {
  private val connections = mutable.HashSet.empty[(Long, Long)]
  private val incoming = mutable.LongMap.empty[Int]
  private val outgoing = mutable.LongMap.empty[Int]

  def observe(entityId: Long, state: BaseState): Unit =
    endpoints(state).foreach { case (from, to) => observeConnection(from, to) }

  private[model] def observeConnection(from: Long, to: Long): Unit = {
    // The routing graph has one adjacency per ordered pair. Junction connectors stay within a node.
    if (from != to && connections.add(from -> to)) {
      incoming(to) = incoming.getOrElse(to, 0) + 1
      outgoing(from) = outgoing.getOrElse(from, 0) + 1
    }
  }

  def degree(nodeId: Long): DirectedDegree =
    DirectedDegree(incoming.getOrElse(nodeId, 0), outgoing.getOrElse(nodeId, 0))

  def weight(entityId: Long): Double = {
    val count = degree(entityId)
    1.0 + incomingFactor * count.incoming + outgoingFactor * count.outgoing
  }
}
