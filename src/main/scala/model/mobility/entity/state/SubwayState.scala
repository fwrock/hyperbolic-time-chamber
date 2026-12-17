package org.interscity.htc

package model.mobility.entity.state

import org.interscity.htc.model.rail.entity.state.model.RailTechnicalSchedule
import org.interscity.htc.model.rail.entity.state.model.RailVehicleMotion

import org.interscity.htc.model.rail.entity.state.model.RailPendingVisit

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.mobility.entity.state.enumeration.{ ActorTypeEnum, MovableStatusEnum }
import org.interscity.htc.model.mobility.entity.state.enumeration.ActorTypeEnum.Subway
import org.interscity.htc.model.mobility.entity.state.model.SubwayNodeState

import scala.collection.mutable

/** `subwayStations` / `passengers` carry `@JsonDeserialize(keyAs = classOf[java.lang.Long])`: on
  * Scala 3, jackson-module-scala only preserves a case class's full Map key/value generics for
  * the *first* constructor parameter, so any later `Map[Long, _]` field silently deserializes its
  * keys as `String` without this annotation (see `BusStationState` for the full explanation).
  */
case class SubwayState(
  override val startTick: Tick = 0,
  capacity: Int,
  numberOfPorts: Int,
  velocity: Double,
  var distance: Double = 0.0,
  boardingTimeByPassenger: Double = 1.5,
  stopTime: Tick,
  @JsonDeserialize(keyAs = classOf[java.lang.Long])
  subwayStations: mutable.Map[Long, Long] = mutable.Map.empty,
  var countUnloadPassenger: Int = 0,
  var countUnloadReceived: Int = 0,
  override val origin: Long,
  override val destination: Long,
  nodeState: SubwayNodeState = SubwayNodeState(),
  @JsonDeserialize(keyAs = classOf[java.lang.Long])
  passengers: mutable.Map[Long, Identify] = mutable.Map.empty,
  var currentPathPosition: Int = 0,
  var line: String,
  override val actorType: ActorTypeEnum = Subway,
  /** Speed factor applied to the velocity when calculating travel time.
    * Values < 1.0 = conservative (slower); > 1.0 = aggressive (faster).
    * Clamped to [0.5, 1.5] on use. Default: 1.0.
    */
  val speedFactor: Double = 1.0,
  var departureTick: Option[Tick] = None,
  var currentLinkLength: Double = 0.0,
  var linkArrivalCounted: Boolean = false,
  var railVisitSequence: Long = 0L,
  var pendingRailVisit: Option[RailPendingVisit] = None,
  var railAlightingAllowed: Boolean = true,
  var railStationId: Option[Long] = None,
  var railStationRevision: Long = 0L,
  @JsonDeserialize(contentAs = classOf[java.lang.Long])
  railOperatorId: Option[Long] = None,
  var serviceDirection: String = "",
  var railTechnicalSchedule: RailTechnicalSchedule = RailTechnicalSchedule(),
  var railMotion: Option[RailVehicleMotion] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Long])
  var railDwellReadyTick: Option[Long] = None,
  var railReportedHeld: Option[Boolean] = None,
  var railNoticeRevision: Long = 0L
) extends MovableState(
      startTick = startTick,
      origin = origin,
      destination = destination,
      actorType = actorType,
      size = -1
    ) {

  def bestRoute: Option[mutable.Queue[(Long, Long)]] = movableBestRoute
  def bestRoute_=(v: Option[mutable.Queue[(Long, Long)]]): Unit = movableBestRoute = v

  def currentPath: Option[(Long, Long)] = movableCurrentPath
  def currentPath_=(v: Option[(Long, Long)]): Unit = movableCurrentPath = v

  def bestCost: Double = movableBestCost
  def bestCost_=(v: Double): Unit = movableBestCost = v

  def status: MovableStatusEnum = movableStatus
  def status_=(v: MovableStatusEnum): Unit = movableStatus = v
}
