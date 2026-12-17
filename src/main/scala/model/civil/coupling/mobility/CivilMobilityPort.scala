package org.interscity.htc.model.civil.coupling.mobility

import org.interscity.htc.model.civil.entity.state.*

trait CivilMobilityPort {
  def civil: CivilState
  def updateCivil(value: CivilState): Unit
  def tick: Long
  def canChangeActivity: Boolean
  def nodeId: Option[Long]
  def atParticipation: Boolean
  def atReturn: Boolean
  def depart(destination: Long, duration: Long): Boolean
  def returnToRoutine(): Boolean
  def restoreRoutine(): Unit
  def moveAtSite(target: org.interscity.htc.model.spatial.geometry.Point2, motionId: Long): Boolean = false
  def requestObservation(): Unit = throw new UnsupportedOperationException("civil perception port unavailable")
  def publishPresence(stationary: Boolean): Unit = ()
  def canDetain: Boolean = canChangeActivity
  def cancelCivilPerception(): Unit = ()
  def scheduleCivilWake(tick: Long): Unit = ()
  def notifyCustodyReleased(arrestId: String): Unit = ()
  def report(data: Map[String, Any], label: String): Unit
}
