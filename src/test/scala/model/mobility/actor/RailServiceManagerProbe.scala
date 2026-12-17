package org.interscity.htc.model.mobility.actor

import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import scala.collection.mutable

class RailServiceManagerProbe(properties: Properties) extends RailServiceManager(properties) {
  val finishes: mutable.ArrayBuffer[Option[Tick]] = mutable.ArrayBuffer.empty
  override protected def simulationEndTick: Tick = 125L
  override protected def report(data: Any, label: String = null): Unit = ()
  override protected def onFinishSpontaneous(scheduleTick: Option[Tick] = None, destruct: Boolean = false): Unit =
    finishes += scheduleTick

  def install(s: RailServiceManagerState): Unit = state = internStateStrings(s)
  def at(tick: Tick): Unit = currentTick = tick
  def snapshot: RailServiceManagerState = state
}
