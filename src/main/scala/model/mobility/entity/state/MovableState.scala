package org.interscity.htc
package model.mobility.entity.state

import org.interscity.htc.core.entity.state.{ BaseState, SpatialPosition, SpatialState }
import org.interscity.htc.core.enumeration.ReportTypeEnum
import org.interscity.htc.model.mobility.entity.state.enumeration.{ ActorTypeEnum, MovableStatusEnum }
import org.interscity.htc.model.mobility.entity.state.enumeration.MovableStatusEnum.RouteWaiting

import scala.collection.mutable

final case class PendingRouteQuery(workerId: Long, originNodeId: Long, destinationNodeId: Long)

abstract class MovableState(
  val startTick: Long,
  val reporterType: ReportTypeEnum = null,
  val scheduleOnTimeManager: Boolean = true,
  var movableBestRoute: Option[mutable.Queue[(Long, Long)]] = None,
  var movableCurrentPath: Option[(Long, Long)] = None,
  var movableCurrentNode: Long = 0L,
  val origin: Long,
  val destination: Long,
  var movableBestCost: Double = Double.MaxValue,
  var movableStatus: MovableStatusEnum = RouteWaiting,
  var movableReachedDestination: Boolean = false,
  val actorType: ActorTypeEnum,
  val size: Double
) extends BaseState(
      startTick = startTick,
      reporterType = reporterType,
      scheduleOnTimeManager = scheduleOnTimeManager
    ) with SpatialState {

  override def initialSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    nodePosition(origin)

  override def currentSpatialPosition(nodePosition: Long => Option[SpatialPosition]): Option[SpatialPosition] =
    nodePosition(if (movableCurrentNode == 0L) origin else movableCurrentNode)

  var pendingEntryOffer: Option[org.interscity.htc.model.disruption.LinkEntryOffer] = None
  var entryOfferConsent: Option[org.interscity.htc.model.disruption.EntryOfferToken] = None
  var disruptionWait: Option[org.interscity.htc.model.disruption.DisruptionWait] = None
  var entryReconsiderTick: Option[Long] = None
  var disruptionControlled: Boolean = false
  var disruptionTimingTick: Long = Long.MinValue
  var disruptionDecisionPending: Boolean = false
  var disruptionRecoveryActive: Boolean = false
  var disruptionObservations: List[org.interscity.htc.model.disruption.DisruptionObservation] = Nil
  var disruptionAvoidLinks: Set[Long] = Set.empty

  // MICRO exit is proactive; the subsequent LeaveLink cleanup does not produce another reply.
  var movableLinkExitReported: Boolean = false
  var movableMicroSchedulingDelegated: Boolean = false
  var movableMicroLeaveHandledByLink: Boolean = false
  var movablePendingRouteQuery: Option[PendingRouteQuery] = None
  var movablePendingJunctionPath: Option[model.PrecomputedRouteItem] = None
  var movableCurrentPathIsJunction: Boolean = false

  def takePendingJunctionPath(): Option[(Long, Long)] = {
    val path = movablePendingJunctionPath.map(p => (p.linkId, p.nodeId))
    movablePendingJunctionPath = None
    path
  }

  def getStatus: MovableStatusEnum = movableStatus

  def updateStatus(newStatus: MovableStatusEnum): Unit = movableStatus = newStatus

  def getBestRoute: Option[mutable.Queue[(Long, Long)]] = movableBestRoute

  def updateBestRoute(newBestRoute: Option[mutable.Queue[(Long, Long)]]): Unit =
    movableBestRoute = newBestRoute

  def getCurrentPath: Option[(Long, Long)] = movableCurrentPath

  def updateCurrentPath(newCurrentPath: Option[(Long, Long)]): Unit =
    movableCurrentPath = newCurrentPath

  def getCurrentNode: Long = movableCurrentNode

  def updateCurrentNode(newCurrentNode: Long): Unit = movableCurrentNode = newCurrentNode

  def getBestCost: Double = movableBestCost

  def updateBestCost(newBestCost: Double): Unit = movableBestCost = newBestCost

  def getReachedDestination: Boolean = movableReachedDestination

  def updateReachedDestination(newReachedDestination: Boolean): Unit = movableReachedDestination =
    newReachedDestination

  def getOrigin: Long = origin

  def getDestination: Long = destination

  def getActorType: ActorTypeEnum = actorType

  def getSize: Double = size
}
