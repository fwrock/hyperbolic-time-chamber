package org.interscity.htc.core.change

import org.interscity.htc.core.actor.manager.BaseManager
import org.interscity.htc.core.entity.state.DefaultState
import org.apache.pekko.actor.{ActorIdentity, ActorRef, Address, ExtendedActorSystem, Identify, RootActorPath, Terminated}
import scala.collection.mutable
import scala.util.control.NonFatal

/** Serializes application, not simulation reads. This per-run child fails closed on restart. */
class ChangeManager(runId: String, definitions: Vector[ChangeModel], nodes: Set[Address],
  simulation: ActorRef, optimistic: Boolean) extends BaseManager[DefaultState]("change-manager") {
  import ChangeWire.*
  private case class Record(request: ChangeRequest, clients: mutable.Set[ActorRef],
    oneShot: mutable.Set[ActorRef] = mutable.Set.empty, var last: Option[ChangeWire] = None)
  private case class Applying(record: Record, revision: Long, scheduled: Boolean,
    var pending: Set[ActorRef] = Set.empty, var committing: Boolean = false, var entityRef: Option[ActorRef] = None)
  private val records = mutable.LinkedHashMap.empty[String, Record]
  private val queue = mutable.Queue.empty[(Record, Boolean)]
  private var endpoints = Map.empty[Address, ActorRef]
  private var ready = Set.empty[ActorRef]
  private var scheduler: Option[ActorRef] = None
  private var bound = false
  private var prepared = false
  private var failed = false
  private var revision = 0L
  private var active: Option[Applying] = None
  private lazy val models = definitions.map(d => d.id -> new ParameterModel(d)).toMap
  private val MaxCommands = 10000

  override def onStart(): Unit = protect {
    require(nodes.nonEmpty && definitions.map(_.id).distinct.size == definitions.size)
    models
    ChangeRuntime(context.system).node
    nodes.foreach(a => context.actorSelection(RootActorPath(a) / "user" / ChangeRuntime.NodeName) ! Identify(a))
  }
  override def preRestart(reason: Throwable, message: Option[Any]): Unit = {
    fail(s"change manager restarted: $reason")
    super.preRestart(reason, message)
  }
  override def postStop(): Unit = {
    endpoints.values.foreach(_ ! End(runId))
    records.values.filterNot(_.last.exists(x => x.isInstanceOf[Applied] || x.isInstanceOf[Rejected]))
      .foreach(r => reply(r, Rejected(r.request.id, "change execution ended", runId)))
    super.postStop()
  }
  private def protect(body: => Unit): Unit = try body catch { case NonFatal(e) => fail(e.toString) }
  private def physical(ref: ActorRef): Address = if (ref.path.address.hasLocalScope)
    context.system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress else ref.path.address
  private def reply(record: Record, result: ChangeWire): Unit = {
    record.last = Some(result); record.clients.foreach(_ ! result)
    if (result.isInstanceOf[Accepted]) { record.clients --= record.oneShot; record.oneShot.clear() }
    if (result.isInstanceOf[Applied] || result.isInstanceOf[Rejected]) record.clients.clear()
  }
  private def fail(reason: String): Unit = if (!failed) {
    failed = true
    active.filter(_.scheduled).foreach(a => scheduler.foreach(_ ! Complete(runId, a.record.request.id, Some(reason))))
    records.values.filterNot(_.last.exists(x => x.isInstanceOf[Applied] || x.isInstanceOf[Rejected]))
      .foreach(r => reply(r, Rejected(r.request.id, reason, runId)))
    simulation ! ChangeManager.Failed(runId, reason)
  }

  private def submit(request: ChangeRequest, oneShot: Boolean = false): Unit = {
    val caller = sender()
    records.get(request.id) match {
      case Some(record) if record.request == request =>
        if (!record.last.exists(x => x.isInstanceOf[Applied] || x.isInstanceOf[Rejected]) &&
          !(oneShot && record.last.nonEmpty)) {
          record.clients += caller
          if (oneShot) record.oneShot += caller
        }
        record.last.foreach(caller ! _)
      case Some(_) => caller ! Rejected(request.id, "command id reused with different contents", request.runId)
      case None =>
        try {
          require(prepared && !failed, "change manager is not ready")
          require(!optimistic, "ChangeManager does not yet support Time Warp")
          require(request.runId == runId && request.id.nonEmpty && request.id.length <= 256, "invalid execution or command id")
          require(records.size < MaxCommands, "per-execution change command limit reached")
          require(request.atTick.forall(_ >= 0L), "negative change tick")
          request.entity.foreach(t => require(t.entityId.nonEmpty && t.classType.nonEmpty, "empty entity target"))
          models.getOrElse(request.modelId, throw new IllegalArgumentException("unregistered change model")).check(request)
          val record = Record(request, mutable.Set(caller))
          if (oneShot) record.oneShot += caller
          records(request.id) = record
          request.atTick match {
            case Some(tick) => if (bound) scheduler.get ! Schedule(runId, request.id, tick)
            case None => reply(record, Accepted(request.id, None, runId)); queue.enqueue(record -> false); dispatch()
          }
        } catch { case NonFatal(e) => caller ! Rejected(request.id, e.toString, request.runId) }
    }
  }

  private def dispatch(): Unit = if (!failed && active.isEmpty && queue.nonEmpty) {
    val (record, scheduled) = queue.dequeue()
    revision = Math.addExact(revision, 1L)
    val change = Applying(record, revision, scheduled)
    active = Some(change)
    record.request.entity match {
      case Some(target) => protect { resolveEntity(target, revision) }
      case None =>
        change.pending = ready
        ready.foreach(_ ! Check(revision, record.request))
    }
  }
  protected def deliverEntity(target: EntityTarget, message: AnyRef): Unit =
    sendToEntity(target.classType, target.entityId, message)
  protected def resolveEntity(target: EntityTarget, seq: Long): Unit = scheduler.filter(_ => bound) match {
    case Some(ref) => ref ! ResolveEntity(runId, seq, target)
    case None => self ! TargetResolved(seq, None, Some("entity changes require the conservative runtime"))
  }

  private def rejected(change: Applying, reason: String): Unit = {
    reply(change.record, Rejected(change.record.request.id, reason, runId))
    if (change.scheduled) scheduler.foreach(_ ! Complete(runId, change.record.request.id, None))
    change.entityRef.foreach(context.unwatch)
    active = None; dispatch()
  }
  private def applied(change: Applying): Unit = {
    if (change.record.request.entity.isEmpty) models(change.record.request.modelId).commit(change.revision, change.record.request)
    reply(change.record, Applied(change.record.request.id, change.revision, change.record.request.atTick, runId))
    if (change.scheduled) scheduler.foreach(_ ! Complete(runId, change.record.request.id, None))
    change.entityRef.foreach(context.unwatch)
    active = None; dispatch()
  }

  override def handleEvent: Receive = {
    case Submit(request) => submit(request, oneShot = true)
    case GetStatus(requestedRunId, id) =>
      val result = if (requestedRunId == runId) records.get(id).map(r => r.last.getOrElse(Pending(id, runId))) else None
      sender() ! result.getOrElse(Unknown(requestedRunId, id))
    case request: ChangeRequest => submit(request)
    case _ if failed => ()
    case org.interscity.htc.core.runtime.accounting.RuntimeFailure(reason) if scheduler.contains(sender()) => fail(reason)
    case ActorIdentity(address: Address, Some(ref)) if nodes(address) && !endpoints.contains(address) =>
      endpoints += address -> ref; context.watch(ref); ref ! Prepare(runId, definitions)
    case ActorIdentity(address: Address, None) if nodes(address) => fail(s"missing change node: $address")
    case NodeReady(`runId`, error) if endpoints.get(physical(sender())).contains(sender()) => protect {
      require(error.isEmpty, error.getOrElse(""))
      ready += sender()
      if (!prepared && ready.size == nodes.size) { prepared = true; simulation ! ChangeManager.Prepared(runId) }
    }
    case ChangeManager.AttachScheduler(ref) if sender() == simulation && scheduler.isEmpty =>
      scheduler = Some(ref); context.watch(ref)
      if (!optimistic) ref ! BindScheduler(runId)
    case SchedulerBound(`runId`) if scheduler.contains(sender()) && !bound =>
      bound = true
      records.values.filter(_.last.isEmpty).foreach(r => sender() ! Schedule(runId, r.request.id, r.request.atTick.get))
    case Scheduled(id) if scheduler.contains(sender()) => records.get(id).filter(_.last.isEmpty)
      .foreach(r => reply(r, Accepted(id, r.request.atTick, runId)))
    case ScheduleRejected("", reason) if scheduler.contains(sender()) && !bound => fail(reason)
    case ScheduleRejected(id, reason) if scheduler.contains(sender()) => records.get(id).foreach(r => reply(r, Rejected(id, reason, runId)))
    case Execute(`runId`, id, tick) if scheduler.contains(sender()) => protect {
      val record = records(id)
      require(record.request.atTick.contains(tick) && record.last.contains(Accepted(id, Some(tick), runId)), "invalid change authorization")
      queue.enqueue(record -> true); dispatch()
    }
    case Checked(seq, error) => active.filter(a => a.revision == seq && !a.committing && a.pending(sender())).foreach { change =>
      error match {
        case Some(reason) => rejected(change, reason)
        case None =>
          change.pending -= sender()
          if (change.pending.isEmpty) {
            change.committing = true; change.pending = ready
            ready.foreach(_ ! Commit(seq, change.record.request))
          }
      }
    }
    case Committed(seq, error) => active.filter(a => a.revision == seq && a.committing && a.pending(sender())).foreach { change => protect {
      require(error.isEmpty, error.getOrElse(""))
      change.pending -= sender()
      if (change.pending.isEmpty) applied(change)
    }}
    case TargetResolved(seq, ref, error) if scheduler.contains(sender()) || sender() == self =>
      active.filter(a => a.revision == seq && !a.committing && a.record.request.entity.nonEmpty && a.entityRef.isEmpty).foreach { change =>
        if (error.nonEmpty || ref.isEmpty) rejected(change, error.getOrElse("entity is not live"))
        else protect {
          change.entityRef = ref; context.watch(ref.get)
          deliverEntity(change.record.request.entity.get, CheckEntity(seq, change.record.request))
        }
      }
    case EntityChecked(seq, error) => active.filter(a => a.revision == seq && !a.committing && a.entityRef.contains(sender())).foreach { change =>
      error match {
        case Some(reason) => rejected(change, reason)
        case None => protect {
          change.committing = true
          deliverEntity(change.record.request.entity.get, ApplyEntity(seq, change.record.request))
        }
      }
    }
    case EntityApplied(seq, error) => active.filter(a => a.revision == seq && a.committing && a.entityRef.contains(sender())).foreach { change => protect {
      require(error.isEmpty, error.getOrElse("")); applied(change)
    }}
    case Terminated(ref) if active.exists(a => a.entityRef.contains(ref) && !a.committing) =>
      rejected(active.get, "entity terminated before applying the change")
    case Terminated(ref) if endpoints.valuesIterator.contains(ref) || scheduler.contains(ref) || active.exists(_.entityRef.contains(ref)) =>
      fail(s"change participant terminated: $ref")
  }
}

object ChangeManager {
  final case class Prepared(runId: String)
  final case class Failed(runId: String, reason: String)
  final case class AttachScheduler(ref: ActorRef)
  def props(runId: String, models: Vector[ChangeModel], nodes: Set[org.apache.pekko.actor.Address],
    simulation: ActorRef, optimistic: Boolean): org.apache.pekko.actor.Props =
    org.apache.pekko.actor.Props(new ChangeManager(runId, models, nodes, simulation, optimistic))
}
