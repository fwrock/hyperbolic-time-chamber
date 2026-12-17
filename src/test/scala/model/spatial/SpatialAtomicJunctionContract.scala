package org.interscity.htc.model.spatial

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

trait SpatialAtomicJunctionRig {
  def request(): Unit
  def cancelRequest(): Unit
  def cancelWalker(): Unit
  def sidewalkWalker(): Unit
  def release(): Unit
  def step(tick: Long): Unit
  def restore(): Unit
  def pending: Int
  def reserved: Int
  def grants: Vector[Long]
  def sequences: Vector[Long]
  def point: Point2
  def validateUnsupported(): Unit
  def waitForExitCapacity(): Unit
}

abstract class SpatialAtomicJunctionContract(namespace: String) extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  protected implicit val system: ActorSystem = ActorSystem(s"AtomicJunction-$namespace",
    ConfigFactory.parseString("pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  protected val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:atomic-junction",
    SpatialGrid(Point2(0, 0), 1), Vector(
      SpatialSurface("approach", SpatialDomainRef(SpatialDomainKind.Link, 1), ConvexArea.rectangle(-3, 0, 0, 6)),
      SpatialSurface("junction", SpatialDomainRef(SpatialDomainKind.Node, 20), ConvexArea.rectangle(0, 0, 10, 6)),
      SpatialSurface("exit", SpatialDomainRef(SpatialDomainKind.Link, 2), ConvexArea.rectangle(10, 0, 13, 6)))))
  protected val spatialConfig = SpatialLinkConfig("junction", SpatialTopologyResources.sha256(topology.definition),
    junction = Vector(SpatialJunctionPassage(700, VehicleFootprint(Pose2(Point2(5, 1.5)), 10, 2))))
  protected def make(walker: Boolean = false, micro: Boolean = true): SpatialAtomicJunctionRig
  override def afterAll(): Unit = { system.terminate(); () }

  s"$namespace atomic spatial junction" should "hold the existing admission queue until the whole crossing is free, then grant once" in {
    for (micro <- Vector(true)) {
      val rig = make(walker = true, micro = micro)
      rig.request()
      rig.pending shouldBe 1
      rig.reserved shouldBe 0
      rig.step(1); rig.step(2)
      rig.grants shouldBe empty
      rig.restore()
      rig.cancelWalker()
      rig.step(3)
      rig.grants shouldBe empty
      rig.step(4)
      rig.grants shouldBe Vector(4L)
      rig.sequences.last shouldBe 7L
      rig.reserved shouldBe 1
      rig.pending shouldBe 0
      rig.restore()
      rig.step(5)
      rig.grants shouldBe Vector(4L)
      rig.release()
      rig.reserved shouldBe 0
    }
  }

  it should "keep pedestrians out of a granted crossing until the native connector releases it" in {
    val rig = make()
    rig.request(); rig.step(1)
    rig.reserved shouldBe 1
    rig.sidewalkWalker()
    rig.step(2); rig.step(3)
    rig.point shouldBe Point2(4.5, 4.5)
    rig.restore()
    rig.step(4)
    rig.point shouldBe Point2(4.5, 4.5)
    rig.release()
    rig.step(5)
    rig.point shouldBe Point2(4.5, 0.5)
  }

  it should "preserve native downstream backpressure without applying the crossing gate to its exit road" in {
    val rig = make()
    rig.request(); rig.step(1)
    rig.waitForExitCapacity()
    rig.grants shouldBe Vector(1L, 1L)
    rig.reserved shouldBe 1
    rig.pending shouldBe 0
    rig.release()
    rig.reserved shouldBe 0
  }

  it should "cancel a buffered request without reserving or consuming a crossing slot" in {
    val rig = make(walker = true)
    rig.request(); rig.cancelRequest()
    rig.restore(); rig.step(1)
    rig.pending shouldBe 0
    rig.reserved shouldBe 0
    rig.grants shouldBe empty
  }

  it should "reject unconfigured envelopes and connectors that do not support whole-vehicle handoff" in {
    make().validateUnsupported()
  }
}
