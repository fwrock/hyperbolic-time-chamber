package org.interscity.htc.model.spatial

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

trait SharedSpatialRoadRig {
  def walk(points: Vector[Point2], speed: Double): Unit
  def enter(front: Double = 0, speed: Double = 0): Unit
  def cancel(): Unit
  def leave(): Unit
  def step(tick: Long): Unit
  def restore(): Unit
  def spatial: SpatialLinkState
  def positions: Vector[Double]
  def pending: Int
  def registered: Int
  def admissions: Vector[Long]
  def exits: Int
  def next: Option[Long]
  def validateUnsupported(): Unit
  def holdAtExit(): Unit
}

abstract class SharedSpatialRoadContract(namespace: String) extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private val routingKey = "htc.routing.cache-strategy"
  private val publishKey = "htc.routing.link-cost.publish-interval"
  private var previousRouting: Option[String] = None
  private var previousPublish: Option[String] = None
  protected implicit val system: ActorSystem = ActorSystem(s"SharedSpatialRoad-$namespace",
    ConfigFactory.parseString("pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off")
      .withFallback(ConfigFactory.load()))
  protected val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:shared-road",
    SpatialGrid(Point2(0, 0), 1), Vector(SpatialSurface("corridor", SpatialDomainRef(SpatialDomainKind.Link, 1),
      ConvexArea.rectangle(0, 0, 40, 6)))))
  protected val spatialConfig = SpatialLinkConfig("sharedroad", SpatialTopologyResources.sha256(topology.definition),
    road = Some(SpatialRoadConfig(Point2(0, 1.5), 2)))
  protected def make(micro: Boolean = true, substeps: Int = 10): SharedSpatialRoadRig
  override def beforeAll(): Unit = {
    previousRouting = org.interscity.htc.core.api.SimulatorSettingsRegistry.getAll.get(routingKey)
    previousPublish = org.interscity.htc.core.api.SimulatorSettingsRegistry.getAll.get(publishKey)
    org.interscity.htc.core.api.SimulatorSettingsRegistry.set(routingKey, "disabled")
    // These actor tests replace transport; avoid pinning the process-wide cache to their disabled routing setting.
    org.interscity.htc.core.api.SimulatorSettingsRegistry.set(publishKey, "1000000")
  }
  override def afterAll(): Unit = {
    previousRouting match {
      case Some(value) => org.interscity.htc.core.api.SimulatorSettingsRegistry.set(routingKey, value)
      case None => org.interscity.htc.core.api.SimulatorSettingsRegistry.clear(routingKey)
    }
    previousPublish match {
      case Some(value) => org.interscity.htc.core.api.SimulatorSettingsRegistry.set(publishKey, value)
      case None => org.interscity.htc.core.api.SimulatorSettingsRegistry.clear(publishKey)
    }
    system.terminate(); ()
  }

  s"$namespace shared spatial road" should "hold vehicles before a pedestrian at every supported substep size and resume after removal" in {
    for (substeps <- Vector(1, 2, 10)) {
      val rig = make(substeps = substeps)
      rig.walk(Vector(Point2(10.5, 1.5), Point2(10.5, 4.5)), 0.1)
      rig.step(1)
      rig.enter(speed = 12)
      for (t <- 2L to 8L) {
        rig.step(t)
        rig.positions.size shouldBe 1
        rig.positions.head should be <= 8.0
        rig.exits shouldBe 0
        if (t == 4L) rig.restore()
      }
      rig.cancel()
      for (t <- 9L to 40L) rig.step(t)
      rig.exits shouldBe 1
      rig.spatial.snapshot.placements shouldBe empty
    }
  }

  it should "keep the whole vehicle at the exit until the native handoff releases it" in {
    val rig = make()
    rig.holdAtExit()
    rig.enter(speed = 18)
    for (t <- 1L to 12L) rig.step(t)
    rig.exits shouldBe 1
    rig.positions shouldBe Vector(40.0)
    rig.registered shouldBe 1
    rig.spatial.vehicleOccupancy.size shouldBe 1
    rig.restore()
    for (t <- 13L to 16L) rig.step(t)
    rig.exits shouldBe 1
    rig.positions shouldBe Vector(40.0)
    rig.leave()
    rig.step(17)
    rig.spatial.vehicleOccupancy shouldBe empty
    rig.registered shouldBe 0
  }

  it should "reject a pedestrian sweep through a vehicle even when the destination cell is free" in {
    val rig = make()
    rig.enter(front = 8)
    rig.walk(Vector(Point2(8.5, 4.5), Point2(8.5, 0.5)), 4)
    rig.step(1)
    rig.step(2)
    rig.spatial.records.head.distanceMeters shouldBe 0.0
    rig.spatial.records.head.placement.get.footprint.pose.position shouldBe Point2(8.5, 4.5)
  }

  it should "restore a queued vehicle and retain a completed pedestrian sweep until the next interval" in {
    val rig = make()
    rig.walk(Vector(Point2(10.5, 1.5), Point2(10.5, 4.5)), 3)
    rig.step(1)
    rig.enter(front = 12)
    rig.pending shouldBe 1
    rig.admissions shouldBe empty
    rig.restore()
    rig.step(2)
    rig.spatial.records.head.status shouldBe SpatialWalkStatus.Completed
    rig.pending shouldBe 1
    rig.spatial.sweptPedestrianCells should not be empty
    rig.restore()
    rig.step(3)
    rig.pending shouldBe 0
    rig.admissions shouldBe Vector(3L)
  }

  it should "queue MESO admission behind road occupancy and release it after pedestrian cancellation" in {
    val rig = make(micro = false)
    rig.walk(Vector(Point2(10.5, 1.5), Point2(10.5, 4.5)), 0.1)
    rig.step(1)
    rig.enter()
    rig.registered shouldBe 0
    rig.pending shouldBe 1
    rig.next shouldBe Some(2L)
    rig.restore()
    rig.cancel()
    rig.step(2)
    rig.pending shouldBe 1
    rig.step(3)
    rig.admissions shouldBe Vector(3L)
    rig.registered shouldBe 1
    rig.leave()
    rig.step(4)
    rig.spatial.vehicleOccupancy shouldBe empty
    rig.next shouldBe None
  }

  it should "reserve the MESO corridor during traversal while keeping the sidewalk usable" in {
    val rig = make(micro = false)
    rig.enter()
    rig.walk(Vector(Point2(8.5, 4.5), Point2(8.5, 0.5)), 4)
    rig.step(1); rig.step(2)
    rig.spatial.records.head.distanceMeters shouldBe 0.0
    rig.spatial.vehicleOccupancy.size shouldBe 1
    rig.leave()
    rig.step(3)
    rig.spatial.records.head.status shouldBe SpatialWalkStatus.Completed
    rig.spatial.records.head.distanceMeters shouldBe 4.0
  }

  it should "leave MESO admission independent of pedestrians confined to the sidewalk" in {
    val rig = make(micro = false)
    rig.walk(Vector(Point2(0.5, 4.5), Point2(2.5, 4.5)), 1)
    rig.step(1)
    rig.enter()
    rig.pending shouldBe 0
    rig.admissions shouldBe Vector(1L)
    rig.registered shouldBe 1
    rig.step(2); rig.step(3)
    rig.spatial.records.head.status shouldBe SpatialWalkStatus.Completed
    rig.registered shouldBe 1
  }

  it should "reject unsupported geometry, mode combinations and entry gaps before admitting vehicles" in {
    make().validateUnsupported()
  }
}
