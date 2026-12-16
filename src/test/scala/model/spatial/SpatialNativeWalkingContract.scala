package org.interscity.htc.model.spatial

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

trait SpatialNativeWalkingRig {
  def wakePerson(tick: Long): Unit
  def wakeLink(tick: Long): Unit
  def deliver(): Unit
  def cancel(): Unit
  def badCompletion(): Unit
  def pending: Int
  def personNext: Option[Long]
  def linkNext: Option[Long]
  def personNode: Option[Long]
  def distance: Double
  def completedTrips: Int
  def physical: Option[SpatialPersonWalk]
  def linkSpatial: Option[SpatialLinkState]
  def checkpoint: (MigrationSnapshot, MigrationSnapshot)
  def restore(value: (MigrationSnapshot, MigrationSnapshot)): Unit
  def finishes: Int
}

abstract class SpatialNativeWalkingContract(namespace: String) extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private val routingKey = "htc.routing.cache-strategy"
  private var previousRouting: Option[String] = None
  protected val topology = SpatialTestNetwork.rectangle(0, 0, 8, 3)
  protected val spatialConfig = SpatialLinkConfig("walkway", SpatialTopologyResources.sha256(topology.definition))
  protected val route = SpatialWalkRoute(1, Vector(Point2(0.5, 0.5), Point2(4.5, 0.5)), 1.0)
  protected implicit val system: ActorSystem = ActorSystem(s"Spatial${namespace}Spec", ConfigFactory.parseString(
    s"""pekko.actor.provider = local
       |pekko.actor.fail-mixed-versions = off
       |htc.routing.cache-strategy = disabled
       |""".stripMargin).withFallback(ConfigFactory.load()))
  override def beforeAll(): Unit = {
    previousRouting = org.interscity.htc.core.api.SimulatorSettingsRegistry.getAll.get(routingKey)
    org.interscity.htc.core.api.SimulatorSettingsRegistry.set(routingKey, "disabled")
  }
  override def afterAll(): Unit = {
    previousRouting match {
      case Some(value) => org.interscity.htc.core.api.SimulatorSettingsRegistry.set(routingKey, value)
      case None => org.interscity.htc.core.api.SimulatorSettingsRegistry.clear(routingKey)
    }
    system.terminate(); ()
  }
  protected def make(enabled: Boolean = true, physicalPlan: Boolean = true): SpatialNativeWalkingRig

  private def depart(rig: SpatialNativeWalkingRig): Unit = {
    rig.wakePerson(0)
    rig.personNext shouldBe Some(1L)
    rig.wakePerson(1)
    rig.deliver()
  }

  s"$namespace physical walking" should "use native Person and Link callbacks until confirmed arrival without a person timer" in {
    val rig = make()
    depart(rig)
    rig.personNext shouldBe None
    rig.linkNext shouldBe Some(2L)
    rig.personNode shouldBe Some(10L)
    rig.physical.get.started shouldBe false
    rig.wakeLink(2); rig.deliver()
    rig.physical.get.started shouldBe true
    rig.linkSpatial.get.snapshot.placements.size shouldBe 1
    rig.wakeLink(3); rig.deliver()
    rig.physical.get.distanceMeters shouldBe 1.0
    rig.distance shouldBe 0.0
    rig.badCompletion()
    rig.personNode shouldBe Some(10L)
    rig.wakePerson(3)
    rig.personNext shouldBe None
    rig.completedTrips shouldBe 0
    for (tick <- 4L to 6L) { rig.wakeLink(tick); rig.deliver() }
    rig.personNode shouldBe Some(20L)
    rig.distance shouldBe 4.0
    rig.completedTrips shouldBe 1
    rig.physical shouldBe None
    rig.linkSpatial.get.snapshot.placements shouldBe empty
    rig.linkNext shouldBe None
    rig.personNext shouldBe Some(100L)
    rig.pending shouldBe 0
    rig.finishes shouldBe 5
  }

  it should "carry the request obligation and physical progress through the real snapshot hooks" in {
    val rig = make()
    depart(rig)
    val pending = rig.checkpoint
    rig.wakeLink(2); rig.deliver()
    rig.wakeLink(3); rig.deliver()
    val active = rig.checkpoint
    rig.restore(pending)
    rig.physical.get.started shouldBe false
    rig.linkSpatial.get.pending.size shouldBe 1
    rig.wakeLink(2); rig.deliver()
    rig.physical.get.started shouldBe true
    rig.restore(active)
    for (tick <- 4L to 6L) { rig.wakeLink(tick); rig.deliver() }
    rig.distance shouldBe 4.0
    rig.completedTrips shouldBe 1
    rig.linkNext shouldBe None
  }

  it should "release occupancy after native person destruction without waiting for another person reply" in {
    val rig = make()
    depart(rig)
    rig.wakeLink(2); rig.deliver()
    rig.cancel(); rig.deliver()
    rig.wakeLink(3)
    rig.linkSpatial.get.snapshot.placements shouldBe empty
    rig.linkNext shouldBe None
    rig.linkSpatial.get.records.head.status shouldBe SpatialWalkStatus.Cancelled
  }

  it should "answer a physical request on a disabled link and report no successful measured walk" in {
    val rig = make(enabled = false)
    depart(rig)
    rig.linkSpatial shouldBe None
    rig.physical shouldBe None
    rig.distance shouldBe 0.0
    rig.pending shouldBe 0
  }

  it should "keep the legacy walking timer when the plan has no physical extension" in {
    val rig = make(enabled = false, physicalPlan = false)
    depart(rig)
    rig.personNext shouldBe Some(4L)
    rig.physical shouldBe None
    rig.linkNext shouldBe None
    rig.pending shouldBe 0
    rig.wakePerson(4)
    rig.distance shouldBe 4.0
    rig.completedTrips shouldBe 1
    rig.personNode shouldBe Some(20L)
  }
}
