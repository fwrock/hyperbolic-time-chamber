package org.interscity.htc
package model.mobility.entity.event.data.link

import core.entity.event.data.BaseEventData

/** Post-load Link registration: validates an explicit Node's connector resolution and seeds
  * Node-managed capacity. Link-managed MESO roads register their mode without a second counter.
  */
case class RegisterLinkCapacityData(
  linkId: Long,
  capacity: Int,
  simulationMode: Option[model.mobility.entity.state.enumeration.SimulationModeEnum] = None,
  capacityManagedByLink: Boolean = false,
  atomicTransfer: Boolean = false,
  junctionPath: Vector[org.interscity.htc.model.spatial.geometry.Point2] = Vector.empty
) extends BaseEventData
