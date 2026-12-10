package org.interscity.htc.core.shared

import org.apache.pekko.actor.{Actor, ActorIdentity, ActorLogging, ActorRef, ActorSystem, Address, CoordinatedShutdown, Identify,
  ExtendedActorSystem, Extension, ExtensionId, ExtensionIdProvider, Props, Terminated}
import org.apache.pekko.Done
import scala.concurrent.Future

/** Process-local entry point, scoped to the ActorSystem rather than a JVM-wide Scala singleton. */
final class SharedState(system: ExtendedActorSystem) extends Extension {
  @volatile private var session: Option[SharedSession] = None
  lazy val node: ActorRef = system.actorOf(SharedStateNode.props(this), SharedStateNode.Name)
  def current: SharedSession = session.getOrElse(throw new IllegalStateException("no shared data execution is prepared"))
  private[shared] def install(value: SharedSession): Unit = synchronized {
    require(session.isEmpty, "another shared data execution is still active")
    session = Some(value)
  }
  private[shared] def end(runId: String): Unit = synchronized {
    session.filter(_.runId == runId).foreach { value => session = None; value.close() }
  }
  CoordinatedShutdown(system).addTask(CoordinatedShutdown.PhaseBeforeServiceUnbind, "close-shared-state") { () =>
    session.foreach(s => end(s.runId))
    Future.successful(Done)
  }
}

object SharedState extends ExtensionId[SharedState] with ExtensionIdProvider {
  override def lookup: ExtensionId[? <: Extension] = SharedState
  override def createExtension(system: ExtendedActorSystem): SharedState = new SharedState(system)
  def enabled(system: ActorSystem): Boolean = system.settings.config.getBoolean("htc.shared-state.enabled")
}

/** Only control messages cross Pekko remoting; shared values travel through Kafka. */
sealed trait SharedStateWire
object SharedStateWire {
  final case class Prepare(runId: String, topic: String) extends SharedStateWire
  final case class Ready(runId: String) extends SharedStateWire
  final case class End(runId: String) extends SharedStateWire
  final case class Failed(runId: String, reason: String) extends SharedStateWire
}

private[shared] class SharedStateNode(service: SharedState,
  factory: SharedSettings => SharedTransport) extends Actor with ActorLogging {
  import SharedStateWire.*
  private case class Started(runId: String)
  private case class Broken(runId: String, reason: String)
  private var owner: Option[(String, ActorRef)] = None
  private var ready = false

  override def postStop(): Unit = owner.foreach((runId, _) => service.end(runId))
  override def preRestart(reason: Throwable, message: Option[Any]): Unit = {
    owner.foreach((runId, ref) => ref ! Failed(runId, s"shared node restarted: $reason"))
    super.preRestart(reason, message)
  }

  override def receive: Receive = {
    case Prepare(runId, topic) if owner.isEmpty =>
      try {
        require(runId.nonEmpty)
        val settings = SharedSettings.from(context.system.settings.config)
        require(settings.topic == topic, "shared data topic differs between nodes")
        val session = new SharedSession(runId, factory(settings), settings.maxValueBytes)
        service.install(session)
        owner = Some(runId -> sender())
        context.watch(sender())
        val selfRef = self
        session.start(() => selfRef ! Started(runId), e => selfRef ! Broken(runId, e.toString))
      } catch {
        case scala.util.control.NonFatal(e) =>
          service.end(runId)
          owner = None
          sender() ! Failed(runId, e.toString)
      }
    case Prepare(runId, _) if owner.contains(runId -> sender()) => if (ready) sender() ! Ready(runId)
    case Prepare(runId, _) => sender() ! Failed(runId, "another shared data execution is active on this node")
    case Started(runId) => owner.filter(_._1 == runId).foreach { (_, ref) => ready = true; ref ! Ready(runId) }
    case Broken(runId, reason) => owner.filter(_._1 == runId).foreach { (_, ref) =>
      ref ! Failed(runId, reason)
      end(runId)
    }
    case End(runId) if owner.contains(runId -> sender()) => end(runId)
    case Terminated(ref) => owner.filter(_._2 == ref).foreach((runId, _) => end(runId))
  }

  private def end(runId: String): Unit = {
    owner.foreach((_, ref) => context.unwatch(ref))
    service.end(runId)
    owner = None
    ready = false
  }
}

private[shared] object SharedStateNode {
  val Name = "shared-state-node"
  def props(service: SharedState): Props = Props(new SharedStateNode(service, KafkaSharedTransport.apply))
}

/** The startup cohort is frozen before loading actors, including nodes beyond the minimum quorum. */
class SharedStateCoordinator(runId: String, nodes: Set[Address], simulation: ActorRef) extends Actor {
  import SharedStateWire.*
  import SharedStateCoordinator.*
  private var waiting = nodes
  private var endpoints = Map.empty[Address, ActorRef]
  private var failed = false

  override def preStart(): Unit = {
    require(nodes.nonEmpty)
    SharedState(context.system).node
    nodes.foreach { address => context.actorSelection(
      org.apache.pekko.actor.RootActorPath(address) / "user" / SharedStateNode.Name) ! Identify(address) }
  }

  override def postStop(): Unit = nodes.foreach { address => context.actorSelection(
    org.apache.pekko.actor.RootActorPath(address) / "user" / SharedStateNode.Name) ! End(runId) }
  override def preRestart(reason: Throwable, message: Option[Any]): Unit = {
    fail(s"shared data coordinator restarted: $reason")
    super.preRestart(reason, message)
  }

  private def address(ref: ActorRef): Address =
    if (ref.path.address.hasLocalScope) context.system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
    else ref.path.address

  private def fail(reason: String): Unit = if (!failed) {
    failed = true
    simulation ! Failure(runId, reason)
  }

  override def receive: Receive = {
    case ActorIdentity(node: Address, Some(ref)) if !failed && nodes(node) && !endpoints.contains(node) =>
      endpoints += node -> ref
      context.watch(ref)
      ref ! Prepare(runId, context.system.settings.config.getString("htc.shared-state.topic"))
    case ActorIdentity(node: Address, None) if nodes(node) => fail(s"shared data endpoint is missing on $node")
    case Ready(`runId`) if !failed && endpoints.get(address(sender())).contains(sender()) =>
      val wasWaiting = waiting.nonEmpty
      waiting -= address(sender())
      if (wasWaiting && waiting.isEmpty) simulation ! Prepared(runId)
    case Failed(`runId`, reason) if endpoints.get(address(sender())).contains(sender()) => fail(reason)
    case Terminated(ref) if endpoints.valuesIterator.contains(ref) => fail(s"shared data node terminated: ${ref.path}")
  }
}

object SharedStateCoordinator {
  final case class Prepared(runId: String)
  final case class Failure(runId: String, reason: String)
  def props(runId: String, nodes: Set[Address], simulation: ActorRef): Props =
    Props(new SharedStateCoordinator(runId, nodes, simulation))
}
