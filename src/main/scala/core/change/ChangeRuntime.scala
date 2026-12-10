package org.interscity.htc.core.change

import org.apache.pekko.actor.{Actor, ActorRef, ActorSystem, CoordinatedShutdown, ExtendedActorSystem,
  Extension, ExtensionId, ExtensionIdProvider, Props, Terminated}
import org.apache.pekko.Done
import org.interscity.htc.core.shared.SharedCodec
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.Future
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

final case class ParameterSnapshot(revision: Long, values: Map[String, String]) {
  def get[A](name: String, codec: SharedCodec[A]): A = codec.decode(values(name))
}

/** One atomic pointer per model; readers never acquire the installation writer's lock. */
private[change] final class ParameterModel(val definition: ChangeModel) {
  val schema = new ChangeSchema(definition.schema)
  val entities = definition.entities.view.mapValues(new ChangeSchema(_)).toMap
  private val initial = ChangeJson.objectValue(definition.parameters)
  schema.validate(initial)
  private def fields(value: com.fasterxml.jackson.databind.JsonNode): Map[String, String] =
    value.fields().asScala.map(e => e.getKey -> e.getValue.toString).toMap
  private val current = new AtomicReference(ParameterSnapshot(0L, fields(initial)))
  def snapshot: ParameterSnapshot = current.get()
  private def merged(patch: String): String = {
    val root = ChangeJson.mapper.createObjectNode()
    snapshot.values.foreach((key, raw) => root.set[com.fasterxml.jackson.databind.JsonNode](key, ChangeJson.mapper.readTree(raw)))
    schema.merge(root.toString, patch)
  }
  def check(request: ChangeRequest): Unit = request.entity match {
    case Some(target) => entities.getOrElse(target.classType, throw new IllegalArgumentException("unregistered entity type")).validatePatch(request.patch)
    case None => merged(request.patch)
  }
  def commit(revision: Long, request: ChangeRequest): Unit = {
    require(request.entity.isEmpty && revision > snapshot.revision, "stale model change")
    val next = ChangeJson.objectValue(merged(request.patch))
    current.set(ParameterSnapshot(revision, fields(next)))
  }
}

final class ChangeSession private[change](val runId: String, val manager: ActorRef, definitions: Vector[ChangeModel]) {
  require(definitions.map(_.id).distinct.size == definitions.size, "duplicate change model id")
  definitions.foreach(m => require(m.id.nonEmpty && m.namespaces.nonEmpty && m.namespaces.forall(_.nonEmpty) &&
    m.namespaces.distinct.size == m.namespaces.size))
  private[change] val models = definitions.map(d => d.id -> new ParameterModel(d)).toMap
  @volatile private var active = true
  def parameters(modelId: String): ParameterSnapshot = { require(active, "change execution has ended"); models(modelId).snapshot }
  private[change] def end(): Unit = active = false
}

final class ChangeRuntime(system: ExtendedActorSystem) extends Extension {
  @volatile private var session: Option[ChangeSession] = None
  lazy val node: ActorRef = system.actorOf(Props(new ChangeNode(this)), ChangeRuntime.NodeName)
  def current: ChangeSession = session.getOrElse(throw new IllegalStateException("no change execution prepared"))
  private[change] def install(value: ChangeSession): Unit = synchronized { require(session.isEmpty); session = Some(value) }
  private[change] def end(runId: String): Unit = synchronized {
    session.filter(_.runId == runId).foreach { s => session = None; s.end() }
  }
  def authorized(runId: String, ref: ActorRef): Boolean = session.exists(s => s.runId == runId && s.manager == ref)

  /** Called on the entity's mailbox thread; every outcome is returned to the ChangeManager. */
  def entityCandidate[S](request: ChangeRequest, caller: ActorRef, entityId: String,
    handler: EntityChangeHandler[S], state: S): String = {
    require(authorized(request.runId, caller), "unauthorized change manager or stale execution")
    require(handler.modelId == request.modelId && request.entity.contains(EntityTarget(handler.classType, entityId)), "entity change target mismatch")
    val schema = current.models(request.modelId).entities(handler.classType)
    require(schema.sameDefinition(handler.schema), "entity handler schema differs from its registered contract")
    schema.merge(handler.parameters(state), request.patch)
  }
  CoordinatedShutdown(system).addTask(CoordinatedShutdown.PhaseBeforeServiceUnbind, "close-change-runtime") { () =>
    session.foreach(s => end(s.runId)); Future.successful(Done)
  }
}

object ChangeRuntime extends ExtensionId[ChangeRuntime] with ExtensionIdProvider {
  val NodeName = "change-node"
  override def lookup: ExtensionId[? <: Extension] = ChangeRuntime
  override def createExtension(system: ExtendedActorSystem): ChangeRuntime = new ChangeRuntime(system)
}

private[change] class ChangeNode(runtime: ChangeRuntime) extends Actor {
  import ChangeWire.*
  private var owner: Option[(String, ActorRef)] = None
  override def postStop(): Unit = owner.foreach((runId, _) => runtime.end(runId))
  override def preRestart(reason: Throwable, message: Option[Any]): Unit = {
    owner.foreach((runId, ref) => ref ! NodeReady(runId, Some(s"change node restarted: $reason")))
    super.preRestart(reason, message)
  }
  private def error(body: => Unit): Option[String] = try { body; None } catch { case NonFatal(e) => Some(e.toString) }
  override def receive: Receive = {
    case Prepare(runId, definitions) if owner.isEmpty =>
      val problem = error {
        require(runId.nonEmpty)
        runtime.install(new ChangeSession(runId, sender(), definitions))
        owner = Some(runId -> sender()); context.watch(sender())
      }
      sender() ! NodeReady(runId, problem)
    case Prepare(runId, _) => sender() ! NodeReady(runId, Some("change execution already active"))
    case Check(revision, request) =>
      sender() ! Checked(revision, error {
        require(runtime.authorized(request.runId, sender()), "unauthorized change")
        runtime.current.models(request.modelId).check(request)
      })
    case Commit(revision, request) =>
      sender() ! Committed(revision, error {
        require(runtime.authorized(request.runId, sender()), "unauthorized change")
        runtime.current.models(request.modelId).commit(revision, request)
      })
    case End(runId) if owner.contains(runId -> sender()) => end(runId)
    case Terminated(ref) => owner.filter(_._2 == ref).foreach((runId, _) => end(runId))
  }
  private def end(runId: String): Unit = {
    owner.foreach((_, ref) => context.unwatch(ref)); runtime.end(runId); owner = None
  }
}
