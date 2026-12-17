package org.interscity.htc.model.civil.entity.event

import org.interscity.htc.core.entity.event.data.BaseEventData
import org.interscity.htc.model.spatial.geometry.Point2

final case class HarPhysicalAttack(sequence: Long, asOfTick: Long, targetPosition: Point2,
  rangeMeters: Double, damage: Double) extends BaseEventData {
  require(sequence > 0 && asOfTick >= 0 && rangeMeters.isFinite && rangeMeters > 0 && damage.isFinite && damage > 0,
    "invalid HAR physical attack")
}
enum HarAttackResult { case Hit, Disabled, Invalid, OutOfRange, Unavailable, Busy, BudgetExceeded, Stale }
final case class HarPhysicalAttackReply(requestSeq: Long, sequence: Long, asOfTick: Long,
  result: HarAttackResult) extends BaseEventData
