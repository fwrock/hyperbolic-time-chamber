package org.interscity.htc
package core.actor

import core.entity.actor.properties.Properties
import core.entity.event.{ ActorInteractionEvent, SpontaneousEvent }
import core.entity.event.control.report.ReportEvent
import core.entity.state.BaseState
import core.enumeration.{ ReportTypeEnum, TimeManagerTypeEnum }
import core.types.Tick

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.{ ActorSystem }
import org.apache.pekko.testkit.{ TestActorRef, TestProbe }
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable
import scala.compiletime.uninitialized
import scala.concurrent.duration.DurationInt

/** Regression coverage for `docs/TIME_WARP_DESIGN.md` §4 (irreversible side effects buffered until
  * GVT passes): `SimulationBaseActor.report()` must not forward to the reporter pipeline
  * immediately under Time Warp the way it always has under conservative mode -- it must hold the
  * `ReportEvent` back until a `SpontaneousEvent` carries a GVT estimate that covers its tick, and
  * must discard (never flush) anything covering a tick a later rollback undoes.
  *
  * Same TestActorRef/real-mailbox harness as `SimulationBaseActorTimeWarpReplaySpec`.
  */
private case class ReportBufferState(startTick: Tick = 0L) extends BaseState(startTick = startTick)

class SimulationBaseActorReportBufferSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {

  private var _system: ActorSystem = uninitialized
  private implicit def system: ActorSystem = _system

  override def beforeAll(): Unit =
    _system = ActorSystem(
      "SimulationBaseActorReportBufferSpec",
      ConfigFactory
        .parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off")
        .withFallback(ConfigFactory.load())
    )

  override def afterAll(): Unit = {
    _system.terminate()
    ()
  }

  /** Each `SpontaneousEvent` OR interaction reports its own tick as `data` -- report() is the only
    * thing under test. `actSpontaneous` is only used to piggyback a GVT and trigger a flush;
    * `actInteractWith` is what the rollback-discard test drives, since the real straggler trigger
    * (`docs/TIME_WARP_DESIGN.md` §10) only lives in `handleInteractWith`, not `handleSpontaneous`
    * (see `SimulationBaseActorStragglerTriggerSpec`, same harness pattern used here).
    */
  private class TestReportActor(properties: Properties) extends SimulationBaseActor[ReportBufferState](properties) {
    var specificReporter: Option[ReportTypeEnum] = None
    var mirror: Boolean = false
    private def emit(tick: Tick): Unit =
      if (mirror) reportMirrored(data = tick, label = "test-report")
      else specificReporter match {
        case Some(kind) => reportToSpecificReporter(kind, tick, "test-report")
        case None => report(data = tick, label = "test-report")
      }

    override protected def actSpontaneous(event: SpontaneousEvent): Unit = {
      emit(event.tick)
      onFinishSpontaneous(Some(event.tick + 1))
    }

    override def actInteractWith(event: ActorInteractionEvent): Unit =
      emit(event.tick)

    def testSetState(s: ReportBufferState): Unit = {
      state = s
      startTick = s.startTick
    }
    def testInitializeRollback(): Unit = rollbackHandler.initialize(startTick)
  }

  private def interaction(tick: Tick, senderId: Long, seq: Long): ActorInteractionEvent =
    ActorInteractionEvent(
      tick = tick,
      lamportTick = tick,
      actorRefId = senderId,
      shardRefId = "test.Sender",
      actorPathRef = s"/user/sender-$senderId",
      actorClassType = "test.Sender",
      eventType = "ping",
      data = "ping",
      resourceId = "res-1",
      seq = seq
    )

  private var nextOwnEntityId = 0L

  private def newActor(timeManagerType: String, timeManagerProbe: TestProbe, reporterProbe: TestProbe,
    additionalReporters: Map[ReportTypeEnum, org.apache.pekko.actor.ActorRef] = Map.empty): TestActorRef[TestReportActor] = {
    nextOwnEntityId += 1
    val ownEntityId = nextOwnEntityId
    val properties = Properties(
      entityId = ownEntityId.toString,
      resourceId = "res-1",
      timeManagers = mutable.Map(timeManagerType -> timeManagerProbe.ref),
      defaultTimeManagerType = timeManagerType,
      reporters = mutable.Map(ReportTypeEnum.parquet -> reporterProbe.ref) ++ additionalReporters
    )
    // LoadBalancedDistributed actors overwrite entityId with self.path.name in preStart -- give
    // TestActorRef an explicit numeric name (matching production's real Pekko-assigned entityId
    // shape) instead of Pekko's auto-generated ("$a"-style) default, which
    // onFinishSpontaneous's Identify(id = getEntityId.toLong, ...) can't parse.
    val ref = TestActorRef(new TestReportActor(properties), ownEntityId.toString)
    // See SimulationBaseActorTimeWarpReplaySpec's newActor doc: PersistentActor recovery is
    // asynchronous even under TestActorRef's CallingThreadDispatcher.
    Thread.sleep(1000)
    ref.underlyingActor.testSetState(ReportBufferState(startTick = 0L))
    if (timeManagerType == TimeManagerTypeEnum.TIME_WARP) ref.underlyingActor.testInitializeRollback()
    ref
  }

  "report() under conservative mode" should "still send to the reporter immediately, unaffected by the buffering added for Time Warp" in {
    val timeManagerProbe = TestProbe()
    val reporterProbe = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.DISCRETE_EVENT, timeManagerProbe, reporterProbe)

    actor ! SpontaneousEvent(tick = 1L, actorRef = timeManagerProbe.ref)

    reporterProbe.expectMsgType[ReportEvent](3.seconds).data shouldBe 1L
  }

  "targeted reports" should "remain immediate under conservative execution" in {
    val tm = TestProbe()
    val reporter = TestProbe()
    val target = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.DISCRETE_EVENT, tm, reporter, Map(ReportTypeEnum.clickhouse -> target.ref))
    actor.underlyingActor.specificReporter = Some(ReportTypeEnum.clickhouse)
    actor ! interaction(1L, 101L, 1L)
    target.expectMsgType[ReportEvent].data shouldBe 1L
    reporter.expectNoMessage(100.millis)
  }

  it should "buffer, cancel, and suppress replay output just like default reports in Time Warp" in {
    val tm = TestProbe()
    val reporter = TestProbe()
    val target = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.TIME_WARP, tm, reporter, Map(ReportTypeEnum.clickhouse -> target.ref))
    actor.underlyingActor.specificReporter = Some(ReportTypeEnum.clickhouse)
    val undone = interaction(3L, 101L, 2L)
    actor ! interaction(1L, 101L, 1L)
    actor ! undone
    target.expectNoMessage(100.millis)
    actor ! undone.copy(isAntiMessage = true)
    actor ! SpontaneousEvent(tick = 4L, actorRef = tm.ref, gvt = Some(10L))

    target.expectMsgType[ReportEvent].data shouldBe 1L
    target.expectNoMessage(100.millis)
    reporter.expectNoMessage(100.millis)
  }

  "mirrored reports" should "release live output only after GVT without using the Kafka actor mailbox" in {
    val tm = TestProbe()
    val reporter = TestProbe()
    val kafka = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.TIME_WARP, tm, reporter, Map(ReportTypeEnum.kafka -> kafka.ref))
    actor.underlyingActor.mirror = true
    val live = core.actor.manager.report.LiveReportOutput(system)
    val before = live.offered.get()
    actor ! interaction(1L, 101L, 1L)
    reporter.expectNoMessage(100.millis)
    kafka.expectNoMessage(100.millis)
    live.offered.get() shouldBe before
    actor ! SpontaneousEvent(tick = 2L, actorRef = tm.ref, gvt = Some(2L))
    reporter.expectMsgType[ReportEvent].data shouldBe 1L
    live.offered.get() shouldBe before + 1L
    reporter.expectNoMessage(100.millis)
    kafka.expectNoMessage(100.millis)
  }

  "report() under Time Warp" should "buffer instead of sending immediately, then flush once a SpontaneousEvent carries a covering GVT" in {
    val timeManagerProbe = TestProbe()
    val reporterProbe = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.TIME_WARP, timeManagerProbe, reporterProbe)

    actor ! SpontaneousEvent(tick = 1L, actorRef = timeManagerProbe.ref)
    reporterProbe.expectNoMessage(500.millis) // buffered, not sent -- §4's whole point

    // A later dispatch carries a GVT that has now passed tick 1 -- the buffered report for tick 1
    // must flush as a side effect of this dispatch, even though this event's own tick is 2.
    actor ! SpontaneousEvent(tick = 2L, actorRef = timeManagerProbe.ref, gvt = Some(2L))

    reporterProbe.expectMsgType[ReportEvent](3.seconds).data shouldBe 1L // flushed tick-1 report
    reporterProbe.expectNoMessage(500.millis) // tick-2's own report is not yet covered by gvt=1
  }

  it should "discard only the cancelled event's report when two interactions share a tick" in {
    val tm = TestProbe()
    val reporter = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.TIME_WARP, tm, reporter)
    actor ! interaction(tick = 10L, senderId = 101L, seq = 1L)
    val cancelled = interaction(tick = 10L, senderId = 101L, seq = 2L)
    actor ! cancelled

    actor ! cancelled.copy(isAntiMessage = true)
    actor ! SpontaneousEvent(tick = 20L, actorRef = tm.ref, gvt = Some(11L))

    reporter.expectMsgType[ReportEvent].data shouldBe 10L
    reporter.expectNoMessage(100.millis)
  }

  it should "discard a buffered report for a tick a real rollback undoes, never flushing it later" in {
    val timeManagerProbe = TestProbe()
    val reporterProbe = TestProbe()
    val actor = newActor(TimeManagerTypeEnum.TIME_WARP, timeManagerProbe, reporterProbe)

    // Two live interactions, processed in order: reports for tick 1 and tick 2 both buffered.
    actor ! interaction(tick = 1L, senderId = 101L, seq = 1L)
    actor ! interaction(tick = 2L, senderId = 101L, seq = 2L)
    reporterProbe.expectNoMessage(500.millis) // both still buffered, no GVT has covered either yet

    // A straggler for tick=1 arrives after -- causally earlier than what this actor already
    // processed (currentTick=2) -- driving the real handleInteractWith straggler trigger
    // (docs/TIME_WARP_DESIGN.md §10), which rolls back to before it via rollbackAndCascade. That
    // undoes both the original tick=1 and tick=2 processing (rollbackTo(1) undoes everything with
    // tick >= 1), discarding both buffered reports, before reprocessing this straggler for real.
    actor ! interaction(tick = 1L, senderId = 102L, seq = 1L)

    // Advance GVT far enough to cover everything. The original tick=1 and tick=2 reports were
    // discarded by the rollback, not merely delayed; what reaches the reporter is the straggler's
    // own report plus the reports of the two undone interactions, which are processed again after
    // it (their senders never retracted them). Exactly three messages, each once.
    actor ! SpontaneousEvent(tick = 5L, actorRef = timeManagerProbe.ref, gvt = Some(10L))

    reporterProbe.receiveN(3, 3.seconds).collect { case r: ReportEvent => r.data } shouldBe Seq(1L, 1L, 2L)
    reporterProbe.expectNoMessage(500.millis)
  }
}
