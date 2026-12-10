package org.interscity.htc.core.change

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ActorRef, ActorSystem, ExtendedActorSystem, Props}
import org.apache.pekko.testkit.TestProbe
import org.apache.pekko.serialization.{SerializationExtension, SerializerWithStringManifest}
import org.interscity.htc.core.actor.BaseActor
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.state.BaseState
import org.interscity.htc.core.shared.SharedCodec
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Await
import scala.concurrent.duration.*

case class ChangeTestState(value: Int = 1, limit: Int = 100) extends BaseState(scheduleOnTimeManager = false)

class ChangeManagerSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  import ChangeFixtures.*
  import ChangeWire.*
  private implicit val system: ActorSystem = ActorSystem("ChangeManagerSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  private val address = system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
  override def afterAll(): Unit = { Await.ready(system.terminate(), 10.seconds); () }
  private class Entity(observer: ActorRef, supported: Boolean = true) extends BaseActor[ChangeTestState](Properties(entityId = "1")) {
    override def onStart(): Unit = { state = ChangeTestState(); onFinishInitialize() }
    override protected def internStateStrings(s: ChangeTestState): ChangeTestState = s
    private val policy = new EntityChangeHandler[ChangeTestState] {
      val modelId = "test"
      val classType = "example.Entity"
      val schema = ChangeFixtures.schema
      def parameters(s: ChangeTestState): String = s"""{"value":${s.value},"limit":${s.limit}}"""
      def applyParameters(s: ChangeTestState, json: String): ChangeTestState = {
        val next = s.copy(value = ChangeJson.objectValue(json).get("value").asInt())
        observer ! next
        next
      }
    }
    override protected def entityChangeHandler: Option[EntityChangeHandler[ChangeTestState]] = Option.when(supported)(policy)
  }
  private class Manager(run: String, simulation: ActorRef, entity: Option[ActorRef], optimistic: Boolean)
    extends ChangeManager(run, Vector(model), Set(address), simulation, optimistic) {
    override protected def resolveEntity(target: EntityTarget, seq: Long): Unit = self ! TargetResolved(seq, entity, None)
    override protected def deliverEntity(target: EntityTarget, message: AnyRef): Unit = entity.get.tell(message, self)
  }
  private def fixture(test: (String, ActorRef, TestProbe) => Unit, entity: Option[ActorRef] = None, optimistic: Boolean = false): Unit = {
    val run = java.util.UUID.randomUUID().toString
    val simulation = TestProbe()
    val manager = system.actorOf(Props(new Manager(run, simulation.ref, entity, optimistic)))
    simulation.expectMsg(ChangeManager.Prepared(run))
    try test(run, manager, simulation)
    finally {
      val monitor = TestProbe(); monitor.watch(manager); system.stop(manager); monitor.expectTerminated(manager)
      monitor.awaitAssert(intercept[IllegalStateException](ChangeRuntime(system).current))
    }
  }

  "ChangeManager" should "apply immediately without a scheduler, preserve snapshots and deduplicate requests" in fixture({ (run, manager, _) =>
    val client = TestProbe()
    val session = ChangeRuntime(system).current
    val before = session.parameters("test")
    val request = ChangeRequest(run, "first", "test", """{"value":9}""")
    client.send(manager, request)
    client.expectMsg(Accepted("first", None, run))
    val result = client.expectMsgType[Applied]
    result.atTick shouldBe None
    before.get("value", SharedCodec.json[Int]("int.v1")) shouldBe 1
    session.parameters("test").get("value", SharedCodec.json[Int]("int.v1")) shouldBe 9
    client.send(manager, request); client.expectMsg(result)
    session.parameters("test").revision shouldBe result.revision
    client.send(manager, request.copy(patch = """{"value":10}"""))
    client.expectMsgType[Rejected].reason should include("reused")
  })

  it should "reject readonly fields, stale executions and unsupported Time Warp" in {
    fixture({ (run, manager, _) =>
      val client = TestProbe()
      client.send(manager, ChangeRequest(run, "readonly", "test", """{"limit":3}"""))
      client.expectMsgType[Rejected]
      client.send(manager, ChangeRequest("old-run", "stale", "test", """{"value":3}"""))
      client.expectMsgType[Rejected]
      ChangeRuntime(system).current.parameters("test").revision shouldBe 0L
    })
    fixture({ (run, manager, _) =>
      val client = TestProbe()
      client.send(manager, ChangeRequest(run, "optimistic", "test", """{"value":3}"""))
      client.expectMsgType[Rejected].reason should include("Time Warp")
    }, optimistic = true)
  }

  it should "wait for a scheduled authorization while immediate changes continue normally" in fixture({ (run, manager, simulation) =>
    val scheduler = TestProbe(); val client = TestProbe()
    simulation.send(manager, ChangeManager.AttachScheduler(scheduler.ref))
    scheduler.expectMsg(BindScheduler(run)); scheduler.send(manager, SchedulerBound(run))
    client.send(manager, ChangeRequest(run, "later", "test", """{"value":8}""", atTick = Some(20L)))
    scheduler.expectMsg(Schedule(run, "later", 20L)); scheduler.send(manager, Scheduled("later"))
    client.expectMsg(Accepted("later", Some(20L), run))
    client.send(manager, ChangeRequest(run, "now", "test", """{"value":4}"""))
    client.expectMsg(Accepted("now", None, run)); client.expectMsgType[Applied].id shouldBe "now"
    scheduler.expectNoMessage(100.millis)
    scheduler.send(manager, Execute(run, "later", 20L))
    val scheduled = client.expectMsgType[Applied]
    scheduled.id shouldBe "later"; scheduled.revision shouldBe 2L
    scheduler.expectMsg(Complete(run, "later", None))
    ChangeRuntime(system).current.parameters("test").get("value", SharedCodec.json[Int]("int.v1")) shouldBe 8
  })

  it should "apply entity changes through the owning mailbox once and answer unsupported operations" in {
    val observed = TestProbe()
    val entity = system.actorOf(Props(new Entity(observed.ref)))
    fixture({ (run, manager, _) =>
      val client = TestProbe()
      val request = ChangeRequest(run, "actor", "test", """{"value":7}""", Some(EntityTarget("example.Entity", "1")))
      client.send(manager, request); client.expectMsg(Accepted("actor", None, run))
      val applied = client.expectMsgType[Applied]
      observed.expectMsg(ChangeTestState(7))
      client.send(manager, request); client.expectMsg(applied); observed.expectNoMessage(100.millis)
      ChangeRuntime(system).current.parameters("test").get("value", SharedCodec.json[Int]("int.v1")) shouldBe 1
    }, Some(entity))
    system.stop(entity)
    val unsupported = system.actorOf(Props(new Entity(observed.ref, supported = false)))
    fixture({ (run, manager, _) =>
      val client = TestProbe()
      client.send(manager, ChangeRequest(run, "unsupported", "test", """{"value":2}""", Some(EntityTarget("example.Entity", "1"))))
      client.expectMsgType[Accepted]; client.expectMsgType[Rejected].reason should include("no runtime change handler")
    }, Some(unsupported))
    system.stop(unsupported)
  }

  it should "round-trip control contracts with the real CBOR binding" in {
    val codecs = SerializationExtension(system)
    val request = ChangeRequest("run", "change", "test", """{"value":3}""", atTick = Some(20))
    val resource = org.interscity.htc.core.modelbinding.GlobalResource("road", "road-network", "json", "/data/city.json")
    val configured = model.copy(resources = Map("roadNetwork" -> resource), bindings = Map("peer" -> "other"))
    val messages: Vector[AnyRef] = Vector(Prepare("run", Vector(configured)), request, Submit(request),
      GetStatus("run", "change"), Unknown("run", "change"), Commit(1, request),
      Applied("change", 1, Some(20), "run"), ApplyEntity(1, request), Execute("run", "change", 20))
    messages.foreach { message =>
      val codec = codecs.findSerializerFor(message).asInstanceOf[SerializerWithStringManifest]
      codec.getClass.getName should include("Jackson")
      codecs.deserialize(codec.toBinary(message), codec.identifier, codec.manifest(message)).get shouldBe message
    }
  }
}
