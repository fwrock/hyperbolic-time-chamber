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
  val modelDefinitions: Vector[ChangeModel] = definitions
  private var loadedResources = Map.empty[(String, String), AnyRef]
  @volatile private var active = true
  private val namespaceIndex = definitions.flatMap(d => d.namespaces.map(_ -> d.id)).groupMap(_._1)(_._2)
  def modelForNamespace(namespace: String): Option[String] = {
    require(active, "change execution has ended")
    val matching = namespaceIndex.getOrElse(namespace, Vector.empty)
    require(matching.size <= 1, s"Namespace '$namespace' needs an explicit model instance id")
    matching.headOption
  }
  def parameters(modelId: String): ParameterSnapshot = { require(active, "change execution has ended"); models(modelId).snapshot }
  def resource(modelId: String, role: String): AnyRef = {
    require(active, "change execution has ended"); loadedResources(modelId -> role)
  }
  private[change] def prepareResources(catalog: org.interscity.htc.core.modelbinding.ModelCatalog): Unit =
    try definitions.foreach(d => catalog.load(d).foreach((role, value) => loadedResources += (d.id -> role) -> value))
    catch { case NonFatal(e) => end(); throw e }
  private[change] def end(): Unit = {
    active = false
    org.interscity.htc.core.api.SimulatorSettingsRegistry.releaseModelParameters(runId)
    loadedResources.values.toVector.distinct.foreach {
      case value: AutoCloseable => try value.close() catch { case NonFatal(_) => () }
      case _ => ()
    }
    loadedResources = Map.empty
  }
}

final class ChangeRuntime(system: ExtendedActorSystem) extends Extension {
  @volatile private var session: Option[ChangeSession] = None
  lazy val node: ActorRef = system.actorOf(Props(new ChangeNode(this)), ChangeRuntime.NodeName)
  def current: ChangeSession = session.getOrElse(throw new IllegalStateException("no change execution prepared"))
  def currentOption: Option[ChangeSession] = session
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
  protected def resourceCatalog: org.interscity.htc.core.modelbinding.ModelCatalog =
    org.interscity.htc.core.modelbinding.ModelBindings.active.modelCatalog
  private class Preparation {
    private var cancelled = false
    private var result: Option[scala.util.Try[ChangeSession]] = None
    def complete(value: scala.util.Try[ChangeSession]): Boolean = synchronized {
      if (cancelled) { value.foreach(_.end()); false }
      else { result = Some(value); true }
    }
    def take(): ChangeSession = synchronized { val value = result.get; result = None; value.get }
    def cancel(): Unit = synchronized { cancelled = true; result.foreach(_.foreach(_.end())); result = None }
  }
  private case class ResourcesReady(runId: String, manager: ActorRef, job: Preparation)
  private var owner: Option[(String, ActorRef)] = None
  private var preparing: Option[Preparation] = None
  override def postStop(): Unit = {
    preparing.foreach(_.cancel()); owner.foreach((runId, _) => runtime.end(runId))
  }
  override def preRestart(reason: Throwable, message: Option[Any]): Unit = {
    owner.foreach((runId, ref) => ref ! NodeReady(runId, Some(s"change node restarted: $reason")))
    super.preRestart(reason, message)
  }
  private def error(body: => Unit): Option[String] = try { body; None } catch { case NonFatal(e) => Some(e.toString) }
  override def receive: Receive = {
    case Prepare(runId, definitions) if owner.isEmpty && preparing.isEmpty =>
      val manager = sender()
      val job = new Preparation
      owner = Some(runId -> manager); context.watch(manager); preparing = Some(job)
      val target = self
      val catalog = resourceCatalog
      val dispatcher = context.system.dispatchers.lookup("pekko.actor.io-dispatcher")
      Future {
        require(runId.nonEmpty)
        val session = new ChangeSession(runId, manager, definitions)
        org.interscity.htc.core.api.SimulatorSettingsRegistry.installModelParameters(runId, catalog.initialSettings(definitions))
        session.prepareResources(catalog)
        session
      }(dispatcher).onComplete(result => if (job.complete(result)) target ! ResourcesReady(runId, manager, job))(scala.concurrent.ExecutionContext.parasitic)
    case ResourcesReady(runId, manager, job) if owner.contains(runId -> manager) && preparing.contains(job) =>
      preparing = None
      val problem = error {
        val value = job.take()
        try runtime.install(value) catch { case NonFatal(e) => value.end(); throw e }
      }
      manager ! NodeReady(runId, problem)
    case ResourcesReady(_, _, job) => job.cancel()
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
    preparing.foreach(_.cancel()); preparing = None
    owner.foreach((_, ref) => context.unwatch(ref)); runtime.end(runId); owner = None
  }
}
