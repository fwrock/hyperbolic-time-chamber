package org.interscity.htc.model.mobility.actor

import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.model.mobility.entity.state.SubwayStationState
import scala.collection.mutable

class RailStationRegistrationProbe(properties: Properties) extends SubwayStation(properties) {
  override protected def report(data: Any, label: String = null): Unit = ()
  val sent: mutable.ArrayBuffer[(Long, String, AnyRef, String)] = mutable.ArrayBuffer.empty
  override protected def sendMessageTo(entityId: Long, shardId: String, data: AnyRef,
    eventType: String, actorType: CreationTypeEnum): Unit = sent += ((entityId, shardId, data, eventType))
  val notices: mutable.ArrayBuffer[org.interscity.htc.model.rail.entity.state.model.RailStationControl] = mutable.ArrayBuffer.empty
  override protected def publishStationNotice(): Unit = notices += state.railControl
  def snapshot: SubwayStationState = state
  def install(s: SubwayStationState): Unit = state = internStateStrings(s)
}
