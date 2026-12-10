package org.interscity.htc.core.shared

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ActorIdentity, ActorRef, ActorSystem, ExtendedActorSystem, Props}
import org.apache.pekko.serialization.{SerializationExtension, SerializerWithStringManifest}
import org.apache.pekko.testkit.TestProbe
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Future
import scala.concurrent.duration.*

class SharedStateLifecycleSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("SharedStateLifecycleSpec",
    ConfigFactory.parseString("pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off")
      .withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }

  private val topic = system.settings.config.getString("htc.shared-state.topic")

  private class Transport extends SharedTransport {
    @volatile var ready: () => Unit = _
    @volatile var failed: Throwable => Unit = _
    @volatile var closed = false
    def start(receive: SharedUpdate => Unit, ok: () => Unit, failure: Throwable => Unit): Unit = { ready = ok; failed = failure }
    def offer(update: SharedUpdate): Option[Future[Unit]] = Some(Future.successful(()))
    def close(): Unit = closed = true
  }

  "shared data lifecycle" should "acknowledge consumer readiness, reject overlapping runs and clean up on owner death" in {
    val service = SharedState(system)
    val transport = new Transport
    val node = system.actorOf(Props(new SharedStateNode(service, _ => transport)))
    val owner = TestProbe(); val other = TestProbe()
    owner.send(node, SharedStateWire.Prepare("first", topic))
    owner.awaitAssert(service.current.runId shouldBe "first")
    owner.expectNoMessage(100.millis)
    transport.ready()
    owner.expectMsg(SharedStateWire.Ready("first"))
    other.send(node, SharedStateWire.Prepare("second", topic))
    other.expectMsgType[SharedStateWire.Failed].runId shouldBe "second"
    val retained = service.current
    system.stop(owner.ref)
    other.awaitAssert(transport.closed shouldBe true)
    an[IllegalStateException] should be thrownBy service.current
    an[IllegalArgumentException] should be thrownBy retained.get(SharedKey("d", "k", SharedCodec.json[String]("v1")))
    system.stop(node)
  }

  it should "answer a preparation failure and allow a fresh run without leaking the previous session" in {
    val service = SharedState(system)
    val transport = new Transport
    val node = system.actorOf(Props(new SharedStateNode(service, _ => transport)))
    val owner = TestProbe()
    owner.send(node, SharedStateWire.Prepare("broken", topic))
    owner.awaitAssert(transport.failed should not be null)
    transport.failed(new IllegalStateException("startup failed"))
    owner.expectMsgType[SharedStateWire.Failed].runId shouldBe "broken"
    owner.awaitAssert(intercept[IllegalStateException](service.current))
    owner.send(node, SharedStateWire.Prepare("next", topic))
    owner.awaitAssert(service.current.runId shouldBe "next")
    owner.expectNoMessage(100.millis)
    transport.ready()
    owner.expectMsg(SharedStateWire.Ready("next"))
    owner.send(node, SharedStateWire.End("broken"))
    owner.send(node, SharedStateWire.Prepare("next", topic))
    owner.expectMsg(SharedStateWire.Ready("next"))
    owner.send(node, SharedStateWire.End("next"))
    owner.awaitAssert(intercept[IllegalStateException](service.current))
    system.stop(node)
  }

  it should "bind every remote control message to Jackson CBOR with Java serialization disabled" in {
    val codec = SerializationExtension(system)
    val messages: List[AnyRef] = List(SharedStateWire.Prepare("run", topic), SharedStateWire.Ready("run"),
      SharedStateWire.End("run"), SharedStateWire.Failed("run", "failure"))
    messages.foreach { message =>
      val serializer = codec.findSerializerFor(message).asInstanceOf[SerializerWithStringManifest]
      serializer.getClass.getName should include("Jackson")
      codec.deserialize(serializer.toBinary(message), serializer.identifier, serializer.manifest(message)).get shouldBe message
    }
  }

  it should "reject a node configured for another topic before acknowledging readiness" in {
    val service = SharedState(system)
    val node = system.actorOf(Props(new SharedStateNode(service, _ => new Transport)))
    val owner = TestProbe()
    owner.send(node, SharedStateWire.Prepare("run", "another-topic"))
    owner.expectMsgType[SharedStateWire.Failed].reason should include("topic differs")
    an[IllegalStateException] should be thrownBy service.current
    system.stop(node)
  }

  private val nodeAddress = system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
  private class Coordinator(simulation: ActorRef) extends SharedStateCoordinator("run", Set(nodeAddress), simulation) {
    override def preStart(): Unit = ()
    override def postStop(): Unit = ()
  }

  "shared data preparation" should "fail if a discovered node disappears before acknowledging readiness" in {
    val simulation = TestProbe(); val endpoint = TestProbe()
    val coordinator = system.actorOf(Props(new Coordinator(simulation.ref)))
    simulation.send(coordinator, ActorIdentity(nodeAddress, Some(endpoint.ref)))
    endpoint.expectMsg(SharedStateWire.Prepare("run", topic))
    simulation.expectNoMessage(100.millis)
    system.stop(endpoint.ref)
    simulation.expectMsgType[SharedStateCoordinator.Failure].runId shouldBe "run"
    system.stop(coordinator)
  }

  it should "acknowledge the barrier once and continue monitoring replicas during execution" in {
    val simulation = TestProbe(); val endpoint = TestProbe()
    val coordinator = system.actorOf(Props(new Coordinator(simulation.ref)))
    simulation.send(coordinator, ActorIdentity(nodeAddress, Some(endpoint.ref)))
    endpoint.expectMsg(SharedStateWire.Prepare("run", topic))
    endpoint.send(coordinator, SharedStateWire.Ready("run"))
    simulation.expectMsg(SharedStateCoordinator.Prepared("run"))
    endpoint.send(coordinator, SharedStateWire.Ready("run"))
    simulation.expectNoMessage(100.millis)
    endpoint.send(coordinator, SharedStateWire.Failed("run", "delivery failed"))
    simulation.expectMsg(SharedStateCoordinator.Failure("run", "delivery failed"))
    system.stop(coordinator)
  }
}
