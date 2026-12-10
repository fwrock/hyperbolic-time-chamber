package org.interscity.htc.core.change

import scala.collection.mutable

/** Owned by the conservative coordinator; reserved ticks participate even without model work. */
final class ChangeSchedule {
  private var ordinal = 0L
  private val entries = mutable.TreeMap.empty[(Long, Long), String]
  private val known = mutable.Map.empty[String, Long]
  def reserve(id: String, tick: Long, released: Option[Long], minimum: Long, horizon: Long): Unit = {
    require(id.nonEmpty && tick >= minimum && tick <= horizon, "change tick outside the execution horizon")
    require(released.forall(tick > _), "change tick has already been released for processing")
    known.get(id) match {
      case Some(existing) => require(existing == tick, "scheduled command id reused")
      case None =>
        ordinal = Math.addExact(ordinal, 1L)
        entries(tick -> ordinal) = id; known(id) = tick
    }
  }
  def next: Option[Long] = entries.headOption.map(_._1._1)
  def pop(): (String, Long) = {
    val (position, id) = entries.head
    entries.remove(position)
    id -> position._1
  }
  def rejectOutside(minimum: Long, horizon: Long): Vector[String] = {
    val rejected = entries.iterator.filter((position, _) => position._1 < minimum || position._1 > horizon).toVector
    rejected.foreach((position, _) => entries.remove(position))
    rejected.map(_._2)
  }
}
