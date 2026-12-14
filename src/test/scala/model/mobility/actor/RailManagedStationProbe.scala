package org.interscity.htc.model.mobility.actor

import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.actor.ShardActorId
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.mobility.entity.state.SubwayStationState
import org.interscity.htc.model.rail.entity.state.model.{RailServiceKey,RailServiceConditions}
import scala.collection.mutable

class RailManagedStationProbe(properties: Properties) extends SubwayStation(properties) {
  override protected lazy val simulationEnd: Tick = 1000L
  val births = mutable.ArrayBuffer.empty[(Long, String)]
  val wakes = mutable.ArrayBuffer.empty[Tick]
  val finishes = mutable.ArrayBuffer.empty[Option[Tick]]
  val sent = mutable.ArrayBuffer.empty[AnyRef]
  override protected def report(data: Any, label: String = null): Unit = ()
  override protected def publishStationNotice(): Unit = ()
  override protected def publishServiceNotice(key: RailServiceKey, conditions: RailServiceConditions, revision: Long, tick: Long): Unit = ()
  override protected def onFinishSpontaneous(scheduleTick: Option[Tick] = None, destruct: Boolean = false): Unit = finishes += scheduleTick
  override protected def scheduleEvent(tick: Tick, resyncAfterRollback: Boolean = false): Unit = wakes += tick
  override protected def sendMessageTo(entityId: Long, shardId: String, data: AnyRef, eventType: String,
    actorType: CreationTypeEnum): Unit = sent += data
  override protected def spawnDynamicActor(classType: String, entityId: Long, stateData: Any,
    relationships: mutable.Map[String, ShardActorId] = mutable.Map.empty): Unit = births += ((entityId, stateData.toString))
  def install(s: SubwayStationState): Unit = state = internStateStrings(s)
  def at(tick: Tick): Unit = currentTick = tick
  def ack(id: Long): Unit = onDynamicActorInitialized(id.toString, "mobility.actor.Subway")
  def snapshot: SubwayStationState = state
}
