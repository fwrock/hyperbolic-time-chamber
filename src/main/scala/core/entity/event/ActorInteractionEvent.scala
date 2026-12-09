package org.interscity.htc
package core.entity.event

import core.types.Tick

import org.htc.protobuf.core.entity.actor.Identify
import org.interscity.htc.core.entity.event.control.rollback.MessageId
import org.interscity.htc.core.enumeration.CreationTypeEnum

case class ActorInteractionEvent(
  tick: Tick,
  lamportTick: Tick,
  actorRefId: Long,
  shardRefId: String,
  actorPathRef: String,
  actorClassType: String,
  eventType: String = "default",
  data: AnyRef,
  actorType: String = CreationTypeEnum.LoadBalancedDistributed.toString,
  resourceId: String,
  seq: Long = 0L,
  isAntiMessage: Boolean = false,
  order: Option[core.runtime.EventOrder] = None,
  sourceEpoch: String = "",
  sourceIncarnation: String = "",
  senderNode: Int = core.cluster.NodeIdentity.stamp
) {

  def toIdentity: Identify = Identify(
    id = actorRefId,
    classType = actorClassType,
    actorRef = actorPathRef
  )

  /** This send's identity for the anti-message cascade — `actorRefId` (the sender) paired with
    * `tick`/`seq`, matching `MessageId`'s shape exactly since both already carry the same
    * `(senderId, tick)` pair; `seq` is the only piece not already present elsewhere on this event.
    * `MessageId.senderId` is still String (unconverted elsewhere, e.g. `SimulationBaseActor`'s own
    * `MessageId(senderId = getEntityId, ...)`), so this is the one legitimate `.toString` -- the
    * inverse edge conversion, not a business-logic re-derivation.
    */
  def messageId: MessageId = MessageId(senderId = actorRefId.toString, tick = tick, seq = seq,
    senderType = if (sourceEpoch.nonEmpty) actorClassType else "", epoch = sourceEpoch, incarnation = sourceIncarnation)
}
