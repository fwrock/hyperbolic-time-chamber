package org.interscity.htc
package model.mobility.actor

import core.actor.manager.loadbalance.migration.MigrationSnapshot
import core.entity.actor.properties.Properties
import core.types.Tick
import model.mobility.entity.state.LinkState

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestActorRef
import org.interscity.htc.core.util.json
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.compiletime.uninitialized

/** Regression coverage for `docs/TIME_WARP_DESIGN.md`'s "Checkpoint-completeness gap" finding
  * (2026-08-07), the last of the five actor types found: `Link` had **no**
  * `buildMigrationSnapshot`/`applyMigrationSnapshot` override at all, so `vehicleEntryTick`/
  * `vehicleWaitingSeconds` -- which feed travel-time math sent to a departing vehicle on leave --
  * were silently lost on any restore. Same harness as `BusMigrationSnapshotSpec`.
  */
class LinkMigrationSnapshotSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {

  private var _system: ActorSystem = uninitialized
  private implicit def system: ActorSystem = _system

  override def beforeAll(): Unit =
    _system = ActorSystem(
      "LinkMigrationSnapshotSpec",
      ConfigFactory
        .parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off")
        .withFallback(ConfigFactory.load())
    )

  override def afterAll(): Unit = {
    _system.terminate()
    ()
  }

  private class TestLink(properties: Properties) extends Link(properties) {
    def testSetState(s: LinkState): Unit = state = s
    def testBuildMigrationSnapshot(): MigrationSnapshot = buildMigrationSnapshot()
    def testApplyMigrationSnapshot(snapshot: MigrationSnapshot): Unit = applyMigrationSnapshot(snapshot)

    def testPutVehicleEntryTick(vehicleId: Long, tick: Tick): Unit = vehicleEntryTick.put(vehicleId, tick)
    def testPutVehicleWaitingSeconds(vehicleId: Long, seconds: Double): Unit = vehicleWaitingSeconds.put(vehicleId, seconds)

    def testVehicleEntryTick: Map[Long, Tick] = vehicleEntryTick.toMap
    def testVehicleWaitingSeconds: Map[Long, Double] = vehicleWaitingSeconds.toMap
    def testSignalAt(tick: Tick) = signalForMicroIntervalEndingAt(tick)
  }

  private def freshState(): LinkState =
    LinkState(
      startTick = 0L,
      from = 1001L,
      to = 1002L,
      length = 250.0,
      lanes = 2,
      speedLimit = 13.9,
      capacity = 1800.0,
      freeSpeed = 13.9
    )

  private var nextEntitySuffix = 0

  private def newTestLink(entityId: String): TestLink = {
    nextEntitySuffix += 1
    TestActorRef(new TestLink(Properties(entityId = entityId)), s"$entityId-$nextEntitySuffix").underlyingActor
  }

  "MESO capacity migration" should "carry pending admission and flow state through the real snapshot hooks" in {
    import model.mobility.entity.state.model.*
    import model.mobility.entity.event.data.EnterLinkData
    import model.mobility.entity.state.enumeration.ActorTypeEnum
    import core.enumeration.CreationTypeEnum
    val source=newTestLink("meso-source")
    source.testSetState(freshState().copy(mesoCapacity=Some(MesoCapacityConfig(1800,2)),
      mesoCapacityState=MesoCapacityState(credit= -0.5,creditTick=Some(10),wakeTick=Some(12),destinationVehicles=List(42),
        entries=List(PendingMesoEntry(9,"mobility.actor.Car",10,77,
          EnterLinkData(ActorTypeEnum.Car,CreationTypeEnum.LoadBalancedDistributed,5,mesoOriginAtEnd=true))))))
    val restored=newTestLink("meso-restored")
    val snapshot=source.testBuildMigrationSnapshot()
    restored.testApplyMigrationSnapshot(snapshot)
    val state=JsonUtil.fromJson[LinkState](restored.testBuildMigrationSnapshot().stateJson)
    state.mesoCapacityState.credit shouldBe -0.5
    state.mesoCapacityState.wakeTick shouldBe Some(12)
    state.mesoCapacityState.destinationVehicles shouldBe List(42L)
    state.mesoCapacityState.entries.head.requestSeq shouldBe 77L
    state.mesoCapacityState.entries.head.data.mesoOriginAtEnd shouldBe true
  }

  "Link.buildMigrationSnapshot" should "capture entry ticks and waiting seconds for every registered vehicle" in {
    val link = newTestLink("link-1")
    link.testSetState(freshState())
    link.testPutVehicleEntryTick(1L, 10L)
    link.testPutVehicleEntryTick(2L, 15L)
    link.testPutVehicleWaitingSeconds(1L, 3.5)

    val snapshot = link.testBuildMigrationSnapshot()

    snapshot.linkVehicleEntryTick shouldBe Map(1L -> 10L, 2L -> 15L)
    snapshot.linkVehicleWaitingSeconds shouldBe Map(1L -> 3.5)
  }

  it should "produce empty maps for a link with no registered vehicles" in {
    val link = newTestLink("link-2")
    link.testSetState(freshState())

    val snapshot = link.testBuildMigrationSnapshot()

    snapshot.linkVehicleEntryTick shouldBe empty
    snapshot.linkVehicleWaitingSeconds shouldBe empty
  }

  "Link.applyMigrationSnapshot" should "restore entry ticks and waiting seconds onto a freshly-constructed actor" in {
    val sourceLink = newTestLink("link-3")
    sourceLink.testSetState(freshState())
    sourceLink.testPutVehicleEntryTick(9L, 42L)
    sourceLink.testPutVehicleWaitingSeconds(9L, 7.0)

    val snapshot = sourceLink.testBuildMigrationSnapshot()

    val rehydratedLink = newTestLink("link-3")
    rehydratedLink.testApplyMigrationSnapshot(snapshot)

    rehydratedLink.testVehicleEntryTick shouldBe Map(9L -> 42L)
    rehydratedLink.testVehicleWaitingSeconds shouldBe Map(9L -> 7.0)
  }

  it should "restore MICRO scheduling and exit signals through model-neutral snapshot metadata" in {
    val link = newTestLink("link-control-state")
    link.testSetState(freshState())
    val original = link.testBuildMigrationSnapshot()
    val controls = Map(
      "hybrid.link.v1.microTickScheduled" -> "true",
      "hybrid.link.v1.signalAtExit" -> "Red",
      "hybrid.link.v2.previousSignalAtExit" -> "Green",
      "hybrid.link.v2.signalAtExitSinceTick" -> "30",
      "hybrid.link.v1.emptyGraceTick" -> "4"
    )
    val encoded = json.JsonUtil.toJson(original.copy(modelSnapshot = controls))
    link.testApplyMigrationSnapshot(json.JsonUtil.fromJson[MigrationSnapshot](encoded))
    link.testBuildMigrationSnapshot().modelSnapshot shouldBe controls
    link.testSignalAt(30L).map(_.toString) shouldBe Some("Green")
    link.testSignalAt(31L).map(_.toString) shouldBe Some("Red")

    link.testApplyMigrationSnapshot(original)
    link.testBuildMigrationSnapshot().modelSnapshot shouldBe original.modelSnapshot
  }

  it should "apply a signal transition to the following interval regardless of same-tick tick delivery" in {
    val link = newTestLink("signal-interval")
    link.testSetState(freshState())
    def signal(tick: Long, phase: model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum): Unit =
      link.actInteractWith(core.entity.event.ActorInteractionEvent(tick, 0L, 1L, "", "", "",
        data = model.mobility.entity.event.data.link.LinkSignalStateData(phase, tick + 30L), resourceId = "test"))
    import model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum.{ Green, Red }
    signal(0L, Green)
    link.testSignalAt(30L) shouldBe Some(Green)
    signal(30L, Red)
    link.testSignalAt(30L) shouldBe Some(Green)
    link.testSignalAt(31L) shouldBe Some(Red)
    val beforeGreen = link.testBuildMigrationSnapshot()
    signal(60L, Green)
    link.testSignalAt(60L) shouldBe Some(Red)
    link.testSignalAt(61L) shouldBe Some(Green)
    link.testApplyMigrationSnapshot(beforeGreen)
    link.testSignalAt(31L) shouldBe Some(Red)
    signal(60L, Green)
    link.testSignalAt(60L) shouldBe Some(Red)
    link.testSignalAt(61L) shouldBe Some(Green)
  }

  it should "leave a rehydrated link with empty maps when none were registered" in {
    val sourceLink = newTestLink("link-4")
    sourceLink.testSetState(freshState())
    val snapshot = sourceLink.testBuildMigrationSnapshot()

    val rehydratedLink = newTestLink("link-4")
    rehydratedLink.testApplyMigrationSnapshot(snapshot)

    rehydratedLink.testVehicleEntryTick shouldBe empty
    rehydratedLink.testVehicleWaitingSeconds shouldBe empty
  }

  it should "not leave stale entries from a pre-existing actor when restoring a smaller snapshot" in {
    val link = newTestLink("link-5")
    link.testSetState(freshState())
    link.testPutVehicleEntryTick(99L, 1L)

    val otherLink = newTestLink("link-6")
    otherLink.testSetState(freshState())
    val emptySnapshot = otherLink.testBuildMigrationSnapshot()
    link.testApplyMigrationSnapshot(emptySnapshot)

    link.testVehicleEntryTick shouldBe empty
  }
}
