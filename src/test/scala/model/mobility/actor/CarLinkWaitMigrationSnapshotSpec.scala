package org.interscity.htc
package model.mobility.actor

import core.actor.manager.loadbalance.migration.MigrationSnapshot
import core.entity.actor.properties.Properties
import core.types.Tick
import model.mobility.entity.state.CarState
import model.mobility.entity.state.enumeration.{ActorTypeEnum, MovableStatusEnum}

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
  * (2026-08-07): `Car`'s own link/signal-wait bookkeeping (`currentLinkId`, `currentLinkLength`,
  * `linkEntryTick`, `mesoExitTick`, `signalWaitUntilTick`, `signalWaitNeedsReverify`) are
  * actor-local `var`s, not part of `CarState`, so — same mechanism as Gap A/B, which this test
  * mirrors — `buildMigrationSnapshot`/`applyMigrationSnapshot` (the primitive `RollbackHistoryHandler`
  * checkpointing reuses verbatim) would silently drop them without `captureCarMigrationFields`/
  * `restoreCarMigrationFields`.
  *
  * Same harness as `PrivateVehicleMigrationSnapshotSpec`: a `TestActorRef` purely to get a valid
  * instance to call protected methods on, no mailbox traffic. `currentLinkId` etc. are `protected`
  * (not `private`) specifically so this spec can set them directly instead of reverse-engineering
  * `LinkInfoData`/`LinkAccessData` payloads just to exercise the capture/restore round trip.
  */
class CarLinkWaitMigrationSnapshotSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {

  private var _system: ActorSystem = uninitialized
  private implicit def system: ActorSystem = _system

  override def beforeAll(): Unit =
    _system = ActorSystem(
      "CarLinkWaitMigrationSnapshotSpec",
      ConfigFactory
        .parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off")
        .withFallback(ConfigFactory.load())
    )

  override def afterAll(): Unit = {
    _system.terminate()
    ()
  }

  private class TestCar(properties: Properties) extends Car(properties) {
    override protected def registerOnTimeManager(tick: Tick): Unit = ()

    def testSetState(s: CarState): Unit = state = s
    def testIntern(s: CarState): CarState = internStateStrings(s)
    def testBuildMigrationSnapshot(): MigrationSnapshot = buildMigrationSnapshot()
    def testApplyMigrationSnapshot(snapshot: MigrationSnapshot): Unit = applyMigrationSnapshot(snapshot)

    def testSetLinkWaitFields(
      linkId: Option[Long],
      linkLength: Double,
      entryTick: Option[Tick],
      exitTick: Option[Tick],
      waitUntil: Option[Tick],
      needsReverify: Boolean
    ): Unit = {
      currentLinkId = linkId
      currentLinkLength = linkLength
      linkEntryTick = entryTick
      mesoExitTick = exitTick
      signalWaitUntilTick = waitUntil
      signalWaitNeedsReverify = needsReverify
    }

    def testCurrentLinkId: Option[Long] = currentLinkId
    def testCurrentLinkLength: Double = currentLinkLength
    def testLinkEntryTick: Option[Tick] = linkEntryTick
    def testMesoExitTick: Option[Tick] = mesoExitTick
    def testSignalWaitUntilTick: Option[Tick] = signalWaitUntilTick
    def testSignalWaitNeedsReverify: Boolean = signalWaitNeedsReverify
  }

  private def freshState(): CarState = {
    val s = CarState(
      startTick = 0L,
      origin = 1001L,
      destination = 1002L,
      actorType = ActorTypeEnum.Car,
      size = 4.5
    )
    s.status = MovableStatusEnum.Moving
    s
  }

  private var nextEntitySuffix = 0

  private def newTestCar(entityId: String): TestCar = {
    nextEntitySuffix += 1
    TestActorRef(new TestCar(Properties(entityId = entityId)), s"$entityId-$nextEntitySuffix").underlyingActor
  }

  "Car.buildMigrationSnapshot" should "capture link occupancy and MESO exit-tick bookkeeping" in {
    val car = newTestCar("car-1")
    car.testSetState(freshState())
    car.testSetLinkWaitFields(
      linkId = Some(42L),
      linkLength = 250.5,
      entryTick = Some(10L),
      exitTick = Some(37L),
      waitUntil = None,
      needsReverify = false
    )

    val snapshot = car.testBuildMigrationSnapshot()

    snapshot.vehicleCurrentLinkId shouldBe 42L
    snapshot.vehicleCurrentLinkLength shouldBe 250.5
    snapshot.vehicleLinkEntryTick shouldBe 10L
    snapshot.vehicleMesoExitTick shouldBe 37L
    snapshot.vehicleSignalWaitUntilTick shouldBe Long.MinValue
    snapshot.vehicleSignalWaitNeedsReverify shouldBe false
  }

  it should "capture a pending signal-wait re-verification" in {
    val car = newTestCar("car-2")
    car.testSetState(freshState())
    car.testSetLinkWaitFields(
      linkId = Some(7L),
      linkLength = 80.0,
      entryTick = Some(5L),
      exitTick = None,
      waitUntil = Some(120L),
      needsReverify = true
    )

    val snapshot = car.testBuildMigrationSnapshot()

    snapshot.vehicleSignalWaitUntilTick shouldBe 120L
    snapshot.vehicleSignalWaitNeedsReverify shouldBe true
    snapshot.vehicleMesoExitTick shouldBe Long.MinValue
  }

  it should "produce sentinel values for a vehicle not currently on any link" in {
    val car = newTestCar("car-3")
    car.testSetState(freshState())
    // Defaults: never entered a link, never waited on a signal.

    val snapshot = car.testBuildMigrationSnapshot()

    snapshot.vehicleCurrentLinkId shouldBe 0L
    snapshot.vehicleCurrentLinkLength shouldBe 0.0
    snapshot.vehicleLinkEntryTick shouldBe Long.MinValue
    snapshot.vehicleMesoExitTick shouldBe Long.MinValue
    snapshot.vehicleSignalWaitUntilTick shouldBe Long.MinValue
    snapshot.vehicleSignalWaitNeedsReverify shouldBe false
  }

  "Car.applyMigrationSnapshot" should "restore link occupancy and signal-wait bookkeeping onto a freshly-constructed actor" in {
    val sourceCar = newTestCar("car-4")
    sourceCar.testSetState(freshState())
    sourceCar.testSetLinkWaitFields(
      linkId = Some(99L),
      linkLength = 400.0,
      entryTick = Some(50L),
      exitTick = None,
      waitUntil = Some(75L),
      needsReverify = true
    )

    val snapshot = sourceCar.testBuildMigrationSnapshot()

    val rehydratedCar = newTestCar("car-4")
    rehydratedCar.testApplyMigrationSnapshot(snapshot)

    rehydratedCar.testCurrentLinkId shouldBe Some(99L)
    rehydratedCar.testCurrentLinkLength shouldBe 400.0
    rehydratedCar.testLinkEntryTick shouldBe Some(50L)
    rehydratedCar.testMesoExitTick shouldBe None
    rehydratedCar.testSignalWaitUntilTick shouldBe Some(75L)
    rehydratedCar.testSignalWaitNeedsReverify shouldBe true
  }

  it should "leave a rehydrated vehicle that was never on a link with no stale link-wait state" in {
    val sourceCar = newTestCar("car-5")
    sourceCar.testSetState(freshState())
    val snapshot = sourceCar.testBuildMigrationSnapshot()

    val rehydratedCar = newTestCar("car-5")
    rehydratedCar.testApplyMigrationSnapshot(snapshot)

    rehydratedCar.testCurrentLinkId shouldBe None
    rehydratedCar.testLinkEntryTick shouldBe None
    rehydratedCar.testMesoExitTick shouldBe None
    rehydratedCar.testSignalWaitUntilTick shouldBe None
    rehydratedCar.testSignalWaitNeedsReverify shouldBe false
  }
  "Car MICRO delegation" should "survive JSON restoration and state interning" in {
    val actor = newTestCar("micro-delegation")
    val saved = freshState()
    saved.movableMicroSchedulingDelegated = true
    saved.movableMicroLeaveHandledByLink = true
    val restored = JsonUtil.fromJson[CarState](json.JsonUtil.toJson(saved))
    val interned = actor.testIntern(restored)
    interned.movableMicroSchedulingDelegated shouldBe true
    interned.movableMicroLeaveHandledByLink shouldBe true
  }

  "Disruption recovery" should "survive checkpoint restoration and str interning" in {
    val actor = newTestCar("disruption-car")
    val saved = freshState()
    val observation = org.interscity.htc.model.disruption.DisruptionObservation(42, 10, true, 0.5, List("flood"))
    val token = org.interscity.htc.model.disruption.EntryOfferToken(501, 42, List("flood"), 0.5, 40)
    saved.pendingEntryOffer = Some(org.interscity.htc.model.disruption.LinkEntryOffer(7, 1, 2, observation, 20, 40, token))
    saved.entryOfferConsent = Some(token)
    saved.entryReconsiderTick = Some(30L)
    saved.disruptionWait = Some(org.interscity.htc.model.disruption.DisruptionWait("1", 501, "entry", 10, Some(42L)))
    saved.disruptionControlled = true
    saved.disruptionDecisionPending = true
    saved.disruptionRecoveryActive = true
    saved.disruptionAvoidLinks = Set(42L)
    saved.journey.reservedAdmissionLink = Some(42L)
    saved.journey.recoveryEntryNeedsAccess = true
    val restored = json.JsonUtil.fromJson[CarState](json.JsonUtil.toJson(saved))
    val interned = actor.testIntern(restored)
    interned.pendingEntryOffer shouldBe saved.pendingEntryOffer
    interned.entryOfferConsent shouldBe saved.entryOfferConsent
    interned.entryReconsiderTick shouldBe Some(30L)
    interned.disruptionWait shouldBe saved.disruptionWait
    interned.disruptionControlled shouldBe true
    interned.disruptionDecisionPending shouldBe true
    interned.disruptionRecoveryActive shouldBe true
    interned.disruptionAvoidLinks shouldBe Set(42L)
    interned.journey.reservedAdmissionLink shouldBe Some(42L)
    interned.journey.recoveryEntryNeedsAccess shouldBe true
  }

}
