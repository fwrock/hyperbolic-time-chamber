package org.interscity.htc.core.change

import org.interscity.htc.core.modelbinding.*
import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ActorSystem, Props}
import org.apache.pekko.testkit.TestProbe
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.Await
import scala.concurrent.duration.*

class ModelPreparationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  import ChangeWire.*
  private implicit val system: ActorSystem = ActorSystem("ModelPreparationSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local").withFallback(ConfigFactory.load()))
  private val schema = """{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","properties":{},"additionalProperties":false}"""
  override def afterAll(): Unit = { Await.ready(system.terminate(), 10.seconds); () }
  private def resource = {
    val path = Files.createTempFile("htc-resource", ".json")
    Files.writeString(path, "{\"data\":42}")
    GlobalResource("data", "test.v1", "json", path.toString)
  }
  private def catalog(load: GlobalResource => AnyRef) = new ModelCatalog(Vector(new ModelModule {
    val namespace = "test"
    val parameterSchema = schema
    override val resourceRoles = Map("dataset" -> Set("test.v1"))
    override def loadResource(r: GlobalResource): AnyRef = load(r)
  }))
  private def definition(r: GlobalResource) = ChangeModel("test", Vector("test"), "{}", schema, resources = Map("dataset" -> r))

  "Node preparation" should "hold readiness until the local loader finishes without blocking the node mailbox" in {
    val started = new CountDownLatch(1); val release = new CountDownLatch(1)
    val ioThread = new AtomicBoolean(false)
    val localCatalog = catalog { r =>
      ioThread.set(Thread.currentThread().isVirtual)
      started.countDown(); require(release.await(10, TimeUnit.SECONDS)); Files.readString(java.nio.file.Path.of(r.path))
    }
    val node = system.actorOf(Props(new ChangeNode(ChangeRuntime(system)) { override protected def resourceCatalog = localCatalog }))
    val owner = TestProbe(); val other = TestProbe(); val run = "prepare-local"
    val r = resource
    try {
      owner.send(node, Prepare(run, Vector(definition(r))))
      started.await(5, TimeUnit.SECONDS) shouldBe true
      ChangeRuntime(system).currentOption shouldBe None
      other.send(node, Prepare("other", Vector.empty))
      other.expectMsgType[NodeReady].error.get should include("already active")
      owner.expectNoMessage(50.millis)
      release.countDown()
      owner.expectMsg(NodeReady(run, None))
      ioThread.get() shouldBe true
      ChangeRuntime(system).current.resource("test", "dataset") shouldBe "{\"data\":42}"
      owner.send(node, End(run)); owner.awaitAssert(ChangeRuntime(system).currentOption shouldBe None)
    } finally { release.countDown(); system.stop(node); Files.deleteIfExists(java.nio.file.Path.of(r.path)) }
  }
  it should "close resources completed after their owner has ended the run" in {
    val started = new CountDownLatch(1); val release = new CountDownLatch(1); val closed = new AtomicBoolean(false)
    val localCatalog = catalog { _ =>
      started.countDown(); require(release.await(10, TimeUnit.SECONDS))
      new AutoCloseable { def close(): Unit = closed.set(true) }
    }
    val node = system.actorOf(Props(new ChangeNode(ChangeRuntime(system)) { override protected def resourceCatalog = localCatalog }))
    val owner = TestProbe(); val monitor = TestProbe(); val r = resource
    try {
      owner.send(node, Prepare("cancelled", Vector(definition(r))))
      started.await(5, TimeUnit.SECONDS) shouldBe true
      monitor.watch(node); system.stop(node); monitor.expectTerminated(node)
      release.countDown()
      monitor.awaitAssert(closed.get() shouldBe true)
      ChangeRuntime(system).currentOption shouldBe None
    } finally { release.countDown(); system.stop(node); Files.deleteIfExists(java.nio.file.Path.of(r.path)) }
  }
  it should "report missing participant files without installing a partial session" in {
    val localCatalog = catalog(_ => "unexpected")
    val node = system.actorOf(Props(new ChangeNode(ChangeRuntime(system)) { override protected def resourceCatalog = localCatalog }))
    val owner = TestProbe(); val r = resource
    Files.deleteIfExists(java.nio.file.Path.of(r.path))
    try {
      owner.send(node, Prepare("missing-file", Vector(definition(r))))
      owner.expectMsgType[NodeReady].error.get should include("does not exist on this node")
      ChangeRuntime(system).currentOption shouldBe None
    } finally system.stop(node)
  }
  it should "reject mismatched digests before invoking a model loader" in {
    val called = new AtomicBoolean(false)
    val localCatalog = catalog { _ => called.set(true); "unexpected" }
    val r = resource
    try {
      val problem = intercept[IllegalArgumentException] {
        localCatalog.load(definition(r.copy(sha256 = Some("0" * 64))))
      }
      problem.getMessage should include("SHA-256 mismatch")
      called.get() shouldBe false
    } finally Files.deleteIfExists(java.nio.file.Path.of(r.path))
  }
}
