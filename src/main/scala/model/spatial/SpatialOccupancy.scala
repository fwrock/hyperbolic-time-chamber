package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import scala.collection.mutable

final class SpatialOccupancy(val topology: SpatialTopology, val domain: Option[SpatialDomainRef] = None) {
  require(domain.forall(owner => topology.cells.valuesIterator.exists(_.owner == owner)),
    "spatial domain has no usable cells in this topology")
  private val grid = topology.grid
  def sweptCells(footprint: SpatialFootprint, destination: Pose2): Either[SpatialRejection, Set[SpatialCellId]] =
    trace(footprint, destination).map(_.keySet)
  private implicit val entityOrder: Ordering[SpatialEntityRef] = Ordering.by(ref => (ref.classType, ref.id))

  private def validateCells(ids: Iterable[SpatialCellId]): Either[SpatialRejection, Unit] =
    if (ids.isEmpty || !ids.forall(topology.cells.contains)) Left(SpatialRejection.OutsideSurface)
    else if (domain.exists(owner => ids.exists(id => topology.cells(id).owner != owner)))
      Left(SpatialRejection.OutsideDomain)
    else Right(())

  def footprintCells(footprint: SpatialFootprint): Either[SpatialRejection, Set[SpatialCellId]] = {
    val result = footprint match {
      case p: PedestrianFootprint => topology.cellAt(p.pose.position).map(cell => Set(cell.id))
        .toRight(SpatialRejection.OutsideSurface)
      case v: VehicleFootprint =>
        val extent = math.hypot(topology.bounds.maxX - topology.bounds.minX, topology.bounds.maxY - topology.bounds.minY)
        if (topology.cellAt(v.pose.position).isEmpty || v.lengthMeters > extent || v.widthMeters > extent)
          return Left(SpatialRejection.OutsideSurface)
        grid.candidates(v.polygon.bounds, inclusiveMax = false, limit = topology.definition.maxCandidateCells)
          .toRight(SpatialRejection.CellBudgetExceeded)
          .map(_.iterator.filter(id => v.polygon.overlapsInterior(grid.area(id), grid.toleranceMeters)).toSet)
    }
    result.flatMap(ids => validateCells(ids).map(_ => ids))
  }

  def occupiedCells(snapshot: SpatialSnapshot): Either[SpatialFailure, Map[SpatialCellId, SpatialEntityRef]] = {
    val occupied = mutable.Map.empty[SpatialCellId, SpatialEntityRef]
    val it = snapshot.placements.sortBy(_.entity).iterator
    while (it.hasNext) {
      val placement = it.next()
      footprintCells(placement.footprint) match {
        case Left(reason) => return Left(SpatialFailure(reason, placement.entity))
        case Right(ids) =>
          if (ids.exists(occupied.contains)) return Left(SpatialFailure(SpatialRejection.Occupied, placement.entity))
          ids.foreach(id => occupied(id) = placement.entity)
      }
    }
    Right(occupied.toMap)
  }

  def add(snapshot: SpatialSnapshot, placement: SpatialPlacement): Either[SpatialFailure, SpatialSnapshot] = {
    snapshot.placements.find(_.entity == placement.entity) match {
      case Some(old) if old == placement => return Right(snapshot)
      case Some(_) => return Left(SpatialFailure(SpatialRejection.DuplicateEntity, placement.entity))
      case None => ()
    }
    for {
      existing <- occupiedCells(snapshot)
      cells <- footprintCells(placement.footprint).left.map(SpatialFailure(_, placement.entity))
      result <- if (cells.exists(existing.contains)) Left(SpatialFailure(SpatialRejection.Occupied, placement.entity))
        else Right(snapshot.copy(revision = Math.addExact(snapshot.revision, 1L),
          placements = (snapshot.placements :+ placement).sortBy(_.entity)))
    } yield result
  }

  def remove(snapshot: SpatialSnapshot, entity: SpatialEntityRef): SpatialSnapshot =
    if (!snapshot.placements.exists(_.entity == entity)) snapshot
    else snapshot.copy(revision = Math.addExact(snapshot.revision, 1L),
      placements = snapshot.placements.filterNot(_.entity == entity))

  private final case class Plan(placement: SpatialPlacement, destination: Pose2, trace: Map[SpatialCellId, TimeSpan]) {
    def at(time: Double): SpatialFootprint = placement.footprint.at(Pose2(
      placement.footprint.pose.position.interpolate(destination.position, time),
      placement.footprint.pose.headingRadians + (destination.headingRadians - placement.footprint.pose.headingRadians) * time))
  }

  private def trace(footprint: SpatialFootprint, destination: Pose2): Either[SpatialRejection, Map[SpatialCellId, TimeSpan]] = {
    val from = footprint.pose.position
    val to = destination.position
    val delta = to - from
    val bounds = footprint match {
      case _: PedestrianFootprint => Bounds2(math.min(from.x, to.x), math.min(from.y, to.y),
        math.max(from.x, to.x), math.max(from.y, to.y))
      case v: VehicleFootprint if v.pose.headingRadians == destination.headingRadians =>
        val a = v.polygon.bounds
        val b = v.at(destination).polygon.bounds
        Bounds2(math.min(a.minX, b.minX), math.min(a.minY, b.minY), math.max(a.maxX, b.maxX), math.max(a.maxY, b.maxY))
      case v: VehicleFootprint =>
        // A rotating body's intermediate corners can leave the hull of its endpoint rectangles.
        val radius = math.hypot(v.lengthMeters, v.widthMeters) / 2.0
        Bounds2(math.min(from.x, to.x) - radius, math.min(from.y, to.y) - radius,
          math.max(from.x, to.x) + radius, math.max(from.y, to.y) + radius)
    }
    val candidates = grid.candidates(bounds, inclusiveMax = true, limit = topology.definition.maxCandidateCells)
      .toRight(SpatialRejection.CellBudgetExceeded)
    candidates.flatMap { ids =>
      val timed = footprint match {
        case p: PedestrianFootprint if from == to => Map(grid.cellAt(from) -> TimeSpan(0.0, 1.0))
        case _: PedestrianFootprint => ids.iterator.flatMap { id =>
          grid.area(id).segmentInterval(from, to).map(id -> _)
        }.toMap
        case v: VehicleFootprint if v.pose.headingRadians == destination.headingRadians => ids.iterator.flatMap { id =>
          v.polygon.translatingInterval(grid.area(id), delta, grid.toleranceMeters).map(id -> _)
        }.toMap
        case _: VehicleFootprint =>
          val envelope = ConvexArea.rectangle(bounds.minX, bounds.minY, bounds.maxX, bounds.maxY)
          ids.iterator.filter(id => envelope.overlapsInterior(grid.area(id), grid.toleranceMeters))
            .map(_ -> TimeSpan(0.0, 1.0)).toMap
      }
      // A clear destination does not authorize crossing another actor's physical domain.
      validateCells(timed.keys).map(_ => timed)
    }
  }

  private def trajectoriesConflict(a: Plan, b: Plan): Boolean = a.trace.exists { case (cell, first) =>
    b.trace.get(cell).exists { second =>
      val begin = math.max(first.begin, second.begin)
      val end = math.min(first.end, second.end)
      if (end > begin) true
      else if (end == begin) {
        // Convoys may vacate/enter a cell at the same instant; swaps still collide there.
        footprintCells(a.at(begin)).toOption.exists(_.contains(cell)) &&
          footprintCells(b.at(begin)).toOption.exists(_.contains(cell))
      } else false
    }
  }

  def resolve(snapshot: SpatialSnapshot, intents: Vector[SpatialMotionIntent], tick: Long): SpatialMovementResult = {
    require(tick >= snapshot.tick, "cannot resolve spatial movement into the past")
    require(occupiedCells(snapshot).isRight, "cannot resolve an invalid spatial snapshot")
    val placements = snapshot.placements.map(p => p.entity -> p).toMap
    val plans = mutable.Map.empty[SpatialEntityRef, Plan]
    val failures = mutable.Map.empty[SpatialEntityRef, SpatialFailure]
    def reject(entity: SpatialEntityRef, reason: SpatialRejection): Unit = {
      plans.remove(entity)
      failures(entity) = SpatialFailure(reason, entity)
    }

    intents.groupBy(_.entity).toVector.sortBy(_._1).foreach { case (entity, commands) =>
      if (commands.size != 1) reject(entity, SpatialRejection.DuplicateIntent)
      else placements.get(entity) match {
        case None => reject(entity, SpatialRejection.UnknownEntity)
        case Some(p) if p.revision != commands.head.expectedLocationRevision => reject(entity, SpatialRejection.StaleRevision)
        case Some(p) =>
          val destination = commands.head.destination
          (for {
            _ <- footprintCells(p.footprint.at(destination))
            swept <- trace(p.footprint, destination)
          } yield swept) match {
            case Left(reason) => reject(entity, reason)
            case Right(swept) => plans(entity) = Plan(p, destination, swept)
          }
      }
    }

    var changed = true
    while (changed) {
      changed = false
      val stationary = snapshot.placements.iterator.filterNot(p => plans.contains(p.entity))
        .flatMap(p => footprintCells(p.footprint).toOption.get).toSet
      val blocked = plans.keys.toVector.sorted.filter(entity => plans(entity).trace.keys.exists(stationary.contains))
      if (blocked.nonEmpty) {
        blocked.foreach(reject(_, SpatialRejection.Occupied))
        changed = true
      } else {
        val byCell = mutable.Map.empty[SpatialCellId, Vector[SpatialEntityRef]]
        plans.keys.toVector.sorted.foreach { entity =>
          plans(entity).trace.keys.foreach(cell => byCell(cell) = byCell.getOrElse(cell, Vector.empty) :+ entity)
        }
        val pairs = byCell.valuesIterator.flatMap { entries =>
          entries.indices.iterator.flatMap(i => entries.iterator.drop(i + 1).map(other => entries(i) -> other))
        }.toSet.toVector.sortBy { case (a, b) => (a.classType, a.id, b.classType, b.id) }
        pairs.find { case (a, b) => trajectoriesConflict(plans(a), plans(b)) }.foreach { case (_, loser) =>
          reject(loser, SpatialRejection.TrajectoryConflict)
          changed = true
        }
      }
    }

    val accepted = plans.keys.toVector.sorted
    val updated = snapshot.placements.map { p => plans.get(p.entity) match {
      case Some(plan) => p.copy(footprint = p.footprint.at(plan.destination), revision = Math.addExact(p.revision, 1L))
      case None => p
    }}.sortBy(_.entity)
    val next = if (accepted.nonEmpty || tick != snapshot.tick)
      snapshot.copy(revision = Math.addExact(snapshot.revision, 1L), tick = tick, placements = updated)
    else snapshot
    require(occupiedCells(next).isRight, "movement resolution violated occupancy conservation")
    SpatialMovementResult(next, accepted, failures.values.toVector.sortBy(_.entity))
  }
}
