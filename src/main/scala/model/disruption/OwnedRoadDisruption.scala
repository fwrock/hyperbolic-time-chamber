package org.interscity.htc.model.disruption

import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.core.entity.event.data.BaseEventData

final case class DynamicDisruptionSource(id: Long, classType: String) {
  require(classType.nonEmpty, "dynamic disruption source requires an actor class")
  def key: String = s"${classType.stripPrefix("org.interscity.htc.model.")}:$id"
}

final case class DynamicDisruptionConfig(enabled: Boolean = false, allowedSources: List[DynamicDisruptionSource] = Nil) {
  require(!enabled || allowedSources.nonEmpty, "dynamic disruptions require explicit allowed sources")
  require(allowedSources.map(_.key).distinct.size == allowedSources.size, "duplicate dynamic disruption source")
}

final case class RoadRestriction(
  cause: DisruptionCause = DisruptionCause.Demonstration,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) closedLanes: List[Int] = Nil,
  closeEntry: Boolean = false,
  blockPassage: Boolean = false,
  speedFactor: Double = 1.0,
  announceClearance: Boolean = false,
  fromPositionMeters: Double = 0.0,
  @JsonDeserialize(contentAs = classOf[java.lang.Double]) toPositionMeters: Option[Double] = None,
  @JsonDeserialize(contentAs = classOf[java.lang.Integer]) affectedLanes: List[Int] = Nil,
  visibilityDistanceMeters: Double = 150.0
) {
  def at(id: String, begin: Long, end: Long): RoadDisruption = RoadDisruption(id, begin, end, cause,
    closedLanes, closeEntry, blockPassage, speedFactor, announceClearance, fromPositionMeters, toPositionMeters,
    affectedLanes, visibilityDistanceMeters)
  at("validate", 0L, 1L)
}

object RoadRestriction {
  def from(event: RoadDisruption): RoadRestriction = RoadRestriction(event.cause, event.closedLanes, event.closeEntry,
    event.blockPassage, event.speedFactor, event.announceClearance, event.fromPositionMeters,
    event.toPositionMeters, event.affectedLanes, event.visibilityDistanceMeters)
}

enum OwnedDisruptionReason:
  case Applied, Duplicate, Superseded, Disabled, Unauthorized, RevisionConflict, PastEffectiveTick, InvalidRestriction, IdCollision

enum DynamicRoadEventType:
  case OwnedDisruptionUpdate, OwnedDisruptionAck, DisruptedTraversalTiming

final case class DisruptedTraversalTiming(entryTick: Long, nextTick: Long, observation: DisruptionObservation) extends BaseEventData

final case class OwnedDisruptionUpdate(channelId: String, revision: Long, effectiveTick: Long,
  validUntilTick: Option[Long] = None, restriction: Option[RoadRestriction] = None) extends BaseEventData {
  require(channelId.nonEmpty && revision > 0 && effectiveTick >= 0, "invalid owned disruption identity or time")
  require(if (restriction.nonEmpty) validUntilTick.exists(_ > effectiveTick) else validUntilTick.isEmpty,
    "an active owned disruption requires a finite future end; clearance has no end")
}

final case class OwnedDisruptionAck(channelId: String, revision: Long, requestSeq: Long,
  accepted: Boolean, reason: OwnedDisruptionReason, appliedRevision: Long) extends BaseEventData

final case class DynamicDisruptionSlot(revision: Long, lastUpdate: OwnedDisruptionUpdate,
  eventId: Option[String] = None, segmentSequence: Long = 0L)
final case class DynamicDisruptionLedger(slots: Map[String, DynamicDisruptionSlot] = Map.empty)
final case class OwnedDisruptionMutation(ledger: DynamicDisruptionLedger, events: List[RoadDisruption],
  accepted: Boolean, reason: OwnedDisruptionReason, appliedRevision: Long)

object OwnedRoadDisruption {
  def apply(config: DynamicDisruptionConfig, ledger: DynamicDisruptionLedger, events: List[RoadDisruption],
    source: DynamicDisruptionSource, update: OwnedDisruptionUpdate, now: Long, lanes: Int, length: Double,
    micro: Boolean): OwnedDisruptionMutation = {
    val key = s"${source.key}:${update.channelId}"
    val previous = ledger.slots.get(key)
    def unchanged(accepted: Boolean, reason: OwnedDisruptionReason) =
      OwnedDisruptionMutation(ledger, events, accepted, reason, previous.fold(0L)(_.revision))
    if (!config.enabled) return unchanged(false, OwnedDisruptionReason.Disabled)
    if (!config.allowedSources.exists(_.key == source.key)) return unchanged(false, OwnedDisruptionReason.Unauthorized)
    previous match {
      case Some(slot) if update.revision < slot.revision => return unchanged(true, OwnedDisruptionReason.Superseded)
      case Some(slot) if update.revision == slot.revision =>
        return unchanged(slot.lastUpdate == update,
          if (slot.lastUpdate == update) OwnedDisruptionReason.Duplicate else OwnedDisruptionReason.RevisionConflict)
      case _ => ()
    }
    if (update.effectiveTick <= now) return unchanged(false, OwnedDisruptionReason.PastEffectiveTick)
    val valid = scala.util.Try {
      update.restriction.foreach { spec =>
        val event = spec.at("validate", update.effectiveTick, update.validUntilTick.get)
        RoadDisruption.validate(List(event), lanes)
        require(event.fromPositionMeters < length && event.toPositionMeters.forall(_ <= length), "outside link")
        require(micro || (event.fromPositionMeters == 0 && event.toPositionMeters.isEmpty && event.affectedLanes.isEmpty),
          "spatial and lane-speed disruptions require MICRO")
      }
    }.isSuccess
    if (!valid) return unchanged(false, OwnedDisruptionReason.InvalidRestriction)

    val current = previous.flatMap(_.eventId).flatMap(id => events.find(_.id == id))
    val merge = for {
      event <- current
      spec <- update.restriction
      if event.beginTick <= update.effectiveTick && event.endTick >= update.effectiveTick && RoadRestriction.from(event) == spec
    } yield event
    var changed = events
    var sequence = previous.fold(0L)(_.segmentSequence)
    var eventId = previous.flatMap(_.eventId)
    merge match {
      case Some(event) => changed = events.map(e => if (e.id == event.id) e.copy(endTick = update.validUntilTick.get) else e)
      case None =>
        current.foreach { event =>
          if (event.endTick > update.effectiveTick) {
            if (event.beginTick >= update.effectiveTick) {
              changed = changed.filterNot(_.id == event.id)
              eventId = None
            } else changed = changed.map(e => if (e.id == event.id) e.copy(endTick = update.effectiveTick) else e)
          }
        }
        update.restriction match {
          case Some(spec) =>
            sequence = Math.addExact(sequence, 1L)
            val id = s"dynamic:$key:$sequence"
            if (changed.exists(_.id == id)) return unchanged(false, OwnedDisruptionReason.IdCollision)
            changed = changed :+ spec.at(id, update.effectiveTick, update.validUntilTick.get)
            eventId = Some(id)
          case None => ()
        }
    }
    val slot = DynamicDisruptionSlot(update.revision, update, eventId, sequence)
    OwnedDisruptionMutation(ledger.copy(slots = ledger.slots.updated(key, slot)), changed, true,
      OwnedDisruptionReason.Applied, update.revision)
  }
}
