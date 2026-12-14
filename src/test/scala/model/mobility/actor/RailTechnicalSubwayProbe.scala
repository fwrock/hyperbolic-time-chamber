package org.interscity.htc.model.mobility.actor

import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.mobility.entity.state.SubwayState
import scala.collection.mutable

class RailTechnicalSubwayProbe(properties: Properties) extends Subway(properties) {
  val finishes = mutable.ArrayBuffer.empty[Option[Tick]]
  val wakes = mutable.ArrayBuffer.empty[Tick]
  val sent = mutable.ArrayBuffer.empty[AnyRef]
  override protected def report(data: Any, label: String = null): Unit = ()
  override protected def onFinishSpontaneous(scheduleTick: Option[Tick] = None, destruct: Boolean = false): Unit = finishes += scheduleTick
  override protected def scheduleEvent(tick: Tick, resyncAfterRollback: Boolean = false): Unit = wakes += tick
  override protected def sendMessageTo(entityId: Long, shardId: String, data: AnyRef, eventType: String,
    actorType: CreationTypeEnum): Unit = sent += data
  def install(s: SubwayState): Unit = state = internStateStrings(s)
  def at(tick: Tick): Unit = currentTick = tick
  def snapshot: SubwayState = state
}
