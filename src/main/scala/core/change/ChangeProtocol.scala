package org.interscity.htc.core.change

import org.apache.pekko.actor.ActorRef

/** Definitions contain small JSON documents, never the contents of external datasets. */
final case class ChangeModel(id: String, namespaces: Vector[String], parameters: String,
  schema: String, entities: Map[String, String] = Map.empty,
  resources: Map[String, org.interscity.htc.core.modelbinding.GlobalResource] = Map.empty,
  bindings: Map[String, String] = Map.empty)
final case class EntityTarget(classType: String, entityId: String)
final case class ChangeRequest(runId: String, id: String, modelId: String, patch: String,
  entity: Option[EntityTarget] = None, atTick: Option[Long] = None) extends ChangeWire

sealed trait ChangeWire
object ChangeWire {
  final case class Pending(id: String, runId: String) extends ChangeWire
  final case class Submit(request: ChangeRequest) extends ChangeWire
  final case class GetStatus(runId: String, id: String) extends ChangeWire
  final case class Unknown(runId: String, id: String) extends ChangeWire
  final case class Accepted(id: String, atTick: Option[Long], runId: String) extends ChangeWire
  final case class Applied(id: String, revision: Long, atTick: Option[Long], runId: String) extends ChangeWire
  final case class Rejected(id: String, reason: String, runId: String) extends ChangeWire
  final case class Prepare(runId: String, models: Vector[ChangeModel]) extends ChangeWire
  final case class NodeReady(runId: String, error: Option[String]) extends ChangeWire
  final case class Check(revision: Long, request: ChangeRequest) extends ChangeWire
  final case class Checked(revision: Long, error: Option[String]) extends ChangeWire
  final case class Commit(revision: Long, request: ChangeRequest) extends ChangeWire
  final case class Committed(revision: Long, error: Option[String]) extends ChangeWire
  final case class CheckEntity(revision: Long, request: ChangeRequest) extends ChangeWire
  final case class ApplyEntity(revision: Long, request: ChangeRequest) extends ChangeWire
  final case class EntityChecked(revision: Long, error: Option[String]) extends ChangeWire
  final case class EntityApplied(revision: Long, error: Option[String]) extends ChangeWire
  final case class ResolveEntity(runId: String, revision: Long, target: EntityTarget) extends ChangeWire
  final case class LookupEntity(revision: Long, target: EntityTarget) extends ChangeWire
  final case class EntityLocation(revision: Long, ref: Option[ActorRef]) extends ChangeWire
  final case class TargetResolved(revision: Long, ref: Option[ActorRef], error: Option[String]) extends ChangeWire
  final case class End(runId: String) extends ChangeWire

  final case class BindScheduler(runId: String) extends ChangeWire
  final case class SchedulerBound(runId: String) extends ChangeWire
  final case class Schedule(runId: String, id: String, tick: Long) extends ChangeWire
  final case class Scheduled(id: String) extends ChangeWire
  final case class ScheduleRejected(id: String, reason: String) extends ChangeWire
  final case class Execute(runId: String, id: String, tick: Long) extends ChangeWire
  final case class Complete(runId: String, id: String, error: Option[String]) extends ChangeWire
}
