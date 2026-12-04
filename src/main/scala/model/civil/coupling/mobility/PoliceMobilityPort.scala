package org.interscity.htc.model.civil.coupling.mobility

import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.RequestCivilArrest

trait PoliceMobilityPort {
  def police: PoliceState
  def updatePolice(value: PoliceState): Unit
  def tick: Long
  def id: Long
  def nodeId: Option[Long]
  def canAct: Boolean
  def requestArrest(request: RequestCivilArrest): Unit
  def publishPresence(stationary: Boolean): Unit
  def beginPatrol(destination: Long, dwellTicks: Long): Boolean
  def report(data: Map[String, Any], label: String): Unit
}
