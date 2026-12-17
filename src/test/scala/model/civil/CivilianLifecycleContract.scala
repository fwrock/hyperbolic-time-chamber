package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.event.FinishEvent
import org.interscity.htc.model.civil.entity.state.*
import org.apache.pekko.actor.ActorSystem
import org.interscity.htc.core.util.json
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

trait CivilTestRig {
  def wake(tick: Long): Unit
  def dispatch(tick: Long): FinishEvent
  def civil: CivilState
  def next: Option[Long]
  def destroyed: Boolean
  def node: Option[Long]
  def traveling: Boolean
  def distance: Double
  def completedTrips: Int
  def completionReported: Boolean
  def reports: List[(String, Map[String, Any])]
  def checkpoint: MigrationSnapshot
  def restore(snapshot: MigrationSnapshot): Unit
  def reply(requestId: Long, observation: org.interscity.htc.model.civil.entity.state.CivilNeighborhoodObservation,
    senderId: Long = 500L): Unit
}

abstract class CivilianLifecycleContract(namespace: String) extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  protected implicit val system: ActorSystem = ActorSystem(s"Civilian${namespace}Spec",
    ConfigFactory.parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  protected def make(config: CivilConfig, terminal: Boolean = false, unreachable: Set[(Long, Long)] = Set.empty): CivilTestRig
  protected val config = CivilConfig(enabled = true, evaluationIntervalTicks = 10L,
    evaluationEndTick = 200L, participationTick = 10L, destinationNodeId = Some(2L), participationDurationTicks = 20L)

  private def runUntil(rig: CivilTestRig, tick: Long): Unit = {
    var count = 0
    while (rig.next.exists(_ <= tick) && !rig.destroyed && count < 500) {
      rig.wake(rig.next.get)
      count += 1
    }
    count should be < 500
  }

  s"$namespace Civilian" should "walk to participation, count only physical presence, and return before resuming the routine" in {
    val rig = make(config)
    rig.wake(0L)
    rig.next shouldBe Some(10L)
    rig.wake(10L)
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.node shouldBe Some(1L)
    rig.next shouldBe Some(11L)
    rig.wake(11L)
    rig.traveling shouldBe true
    rig.next shouldBe Some(21L)
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.wake(21L)
    rig.node shouldBe Some(2L)
    rig.civil.phase shouldBe ParticipationPhase.Present
    rig.civil.presentUntilTick shouldBe Some(41L)
    rig.wake(31L)
    rig.node shouldBe Some(2L)
    rig.traveling shouldBe false
    rig.next shouldBe Some(41L)
    rig.wake(41L)
    rig.civil.phase shouldBe ParticipationPhase.Returning
    rig.wake(42L)
    rig.next shouldBe Some(62L)
    rig.wake(62L)
    rig.node shouldBe Some(1L)
    rig.civil.phase shouldBe ParticipationPhase.Completed
    rig.civil.status shouldBe CivilStatus.Inactive
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.distance shouldBe 84.0
    rig.completedTrips shouldBe 3
    rig.destroyed shouldBe true
    rig.reports.count(_._1 == "civil_transition") shouldBe 4
  }

  it should "return physically to the next activity when configured to skip the interrupted one" in {
    val rig = make(config.copy(resumePolicy = CivilResumePolicy.NextActivity))
    rig.wake(0L)
    runUntil(rig, 100L)
    rig.civil.phase shouldBe ParticipationPhase.Completed
    rig.node shouldBe Some(3L)
    rig.distance shouldBe 70.0
    rig.completedTrips shouldBe 2
    rig.reports.count(_._1 == "civil_transition") shouldBe 4
  }

  it should "leave the normal plan intact when disabled" in {
    val rig = make(config.copy(enabled = false))
    rig.wake(0L)
    rig.next shouldBe Some(1000L)
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.distance shouldBe 42.0
    rig.completedTrips shouldBe 1
    rig.reports.exists(_._1.startsWith("civil_")) shouldBe false
    rig.destroyed shouldBe true
  }

  it should "keep the actor available after its routine ends without reporting premature completion" in {
    val rig = make(config.copy(evaluationStartTick = 10L), terminal = true)
    rig.wake(0L)
    rig.wake(5L)
    rig.destroyed shouldBe false
    rig.completionReported shouldBe false
    rig.next shouldBe Some(10L)
    runUntil(rig, 199L)
    rig.civil.phase shouldBe ParticipationPhase.Completed
    rig.node shouldBe Some(1L)
    rig.distance shouldBe 42.0
    rig.completedTrips shouldBe 2
    rig.destroyed shouldBe false
    runUntil(rig, 200L)
    rig.destroyed shouldBe true
    rig.completionReported shouldBe true
  }

  it should "honor disabling retention after plan completion" in {
    val rig = make(config.copy(keepAliveAfterPlan = false), terminal = true)
    rig.wake(0L)
    runUntil(rig, 10L)
    rig.destroyed shouldBe true
    rig.civil.phase shouldBe ParticipationPhase.Routine
  }

  it should "defer decisions during an existing walking trip" in {
    val rig = make(config.copy(participationTick = 1010L, evaluationEndTick = 1500L,
      evaluationIntervalTicks = 10L))
    rig.wake(0L)
    runUntil(rig, 1000L)
    rig.traveling shouldBe true
    rig.next shouldBe Some(1031L)
    rig.civil.phase shouldBe ParticipationPhase.Routine
    rig.wake(1031L)
    rig.node shouldBe Some(3L)
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.next shouldBe Some(1032L)
  }

  it should "reject an unreachable participation site without moving or replacing the routine" in {
    val rig = make(config, unreachable = Set((1L, 2L)))
    rig.wake(0L)
    runUntil(rig, 200L)
    rig.node shouldBe Some(1L)
    rig.civil.phase shouldBe ParticipationPhase.Routine
    rig.distance shouldBe 0.0
    rig.reports.exists(_._1 == "civil_route_unavailable") shouldBe true
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.distance shouldBe 42.0
  }

  it should "wait at the site when the return is unreachable, including after the evaluation window closes" in {
    val rig = make(config.copy(evaluationEndTick = 40L), unreachable = Set((2L, 1L)))
    rig.wake(0L)
    runUntil(rig, 150L)
    rig.node shouldBe Some(2L)
    rig.civil.phase shouldBe ParticipationPhase.Present
    rig.distance shouldBe 14.0
    rig.completedTrips shouldBe 1
    rig.destroyed shouldBe false
    rig.reports.exists(_._1 == "civil_return_unavailable") shouldBe true
  }

  it should "restore outbound progress, suspended routine and wake times from a serialized snapshot" in {
    val rig = make(config)
    rig.wake(0L)
    rig.wake(10L)
    rig.wake(11L)
    val snapshot = JsonUtil.fromJson[MigrationSnapshot](
      json.JsonUtil.toJson(rig.checkpoint))
    runUntil(rig, 100L)
    rig.node shouldBe Some(1L)
    rig.restore(snapshot)
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.traveling shouldBe true
    rig.node shouldBe Some(1L)
    rig.wake(21L)
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.distance shouldBe 84.0
    rig.completedTrips shouldBe 3
  }

  it should "resolve each native spontaneous dispatch once with the correct mobility or social wake" in {
    val rig = make(config)
    for ((tick, expected) <- List(0L -> 10L, 10L -> 11L, 11L -> 21L, 21L -> 31L, 31L -> 41L)) {
      val finished = rig.dispatch(tick)
      finished.end shouldBe tick
      finished.scheduleTick shouldBe Some(expected.toString)
      finished.destruct shouldBe false
    }
    rig.node shouldBe Some(2L)
    rig.civil.phase shouldBe ParticipationPhase.Present
  }

  it should "persist a perception wait and reject stale or unrelated replies before applying an Epstein decision" in {
    val parameters = config.copy(behavior = CivilBehaviorKind.Epstein,
      environment = Some(CivilEnvironmentRef(500L)),
      epstein = org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig(hardship = Some(0.9), riskAversion = Some(1.0)))
    val rig = make(parameters)
    rig.wake(0L)
    rig.next shouldBe None
    rig.civil.pendingPerception.map(_.requestId) shouldBe Some(1L)
    rig.completedTrips shouldBe 0
    val checkpoint = json.JsonUtil.fromJson[MigrationSnapshot](
      json.JsonUtil.toJson(rig.checkpoint))
    val quietStreet = CivilNeighborhoodObservation(0L, 1L, 0, 0, 0.0)
    rig.reply(99L, quietStreet)
    rig.reply(1L, quietStreet, senderId = 501L)
    rig.civil.pendingPerception should not be empty
    rig.reply(1L, quietStreet)
    rig.next shouldBe Some(1L)
    rig.civil.pendingPerception shouldBe None
    rig.civil.status shouldBe CivilStatus.Active
    val traits = rig.civil.epsteinTraits
    rig.restore(checkpoint)
    rig.civil.pendingPerception.map(_.requestId) shouldBe Some(1L)
    rig.civil.epsteinTraits shouldBe traits
    rig.reply(1L, quietStreet)
    rig.wake(1L)
    rig.next shouldBe Some(11L)
    rig.wake(11L)
    rig.civil.phase shouldBe ParticipationPhase.Present
    rig.civil.pendingPerception.map(_.requestId) shouldBe Some(2L)
    rig.next shouldBe None
    rig.reply(1L, quietStreet)
    rig.civil.pendingPerception.map(_.requestId) shouldBe Some(2L)
    rig.reply(2L, CivilNeighborhoodObservation(11L, 2L, 0, 1, 0.0))
    rig.civil.status shouldBe CivilStatus.Inactive
    rig.civil.phase shouldBe ParticipationPhase.Returning
    rig.next shouldBe Some(12L)
  }

  it should "keep social activation independent from the ability to reach the participation site" in {
    val parameters = config.copy(behavior = CivilBehaviorKind.Epstein,
      environment = Some(CivilEnvironmentRef(500L)),
      epstein = org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig(hardship = Some(0.9), riskAversion = Some(1.0)))
    val rig = make(parameters, unreachable = Set((1L, 2L)))
    rig.wake(0L)
    rig.reply(1L, CivilNeighborhoodObservation(0L, 1L, 0, 0, 0.0))
    rig.civil.status shouldBe CivilStatus.Active
    rig.civil.phase shouldBe ParticipationPhase.Routine
    rig.node shouldBe Some(1L)
    rig.completedTrips shouldBe 0
    rig.next shouldBe Some(10L)
    rig.wake(10L)
    rig.reply(2L, CivilNeighborhoodObservation(10L, 1L, 0, 1, 0.0))
    rig.civil.status shouldBe CivilStatus.Inactive
    rig.node shouldBe Some(1L)
    rig.distance shouldBe 0.0
  }
  it should "execute the selectable Lemos profile through native observation and snapshot hooks" in {
    import org.interscity.htc.model.civil.behavior.lemos.*
    import org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig
    val parameters = config.copy(behavior = CivilBehaviorKind.Lemos2015, environment = Some(CivilEnvironmentRef(500)),
      lemos = LemosConfig(initialLegitimacy = 0.85, individual = EpsteinConfig(hardship = Some(1), riskAversion = Some(0))))
    val rig = make(parameters)
    rig.wake(0)
    rig.civil.pendingPerception.map(_.requestId) shouldBe Some(1L)
    rig.restore(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(rig.checkpoint)))
    rig.reply(1, CivilNeighborhoodObservation(0, 1, 0, 0, 1,
      Some(LemosObservation(LemosCounts(quiet = 1), LemosCounts(quiet = 1)))))
    rig.civil.status shouldBe CivilStatus.Active
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.civil.lastLemosEvaluation.get.counts.total shouldBe 1L
    rig.reports.exists(_._1 == "civil_lemos_decision") shouldBe true
    rig.civil.epsteinTraits shouldBe None
    rig.civil.lemosTraits should not be empty
  }

  it should "depart at an independent scheduled tick and leave at the absolute event end" in {
    val rig = make(config.copy(participationTick = 7L, eventEndTick = Some(30L),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled))))
    rig.dispatch(0L).scheduleTick shouldBe Some("7")
    rig.dispatch(7L).scheduleTick shouldBe Some("8")
    rig.civil.adhesionAcceptedTick shouldBe Some(7L)
    rig.wake(8L)
    rig.wake(18L)
    rig.civil.phase shouldBe ParticipationPhase.Present
    rig.civil.presentUntilTick shouldBe Some(30L)
    runUntil(rig, 30L)
    rig.civil.phase shouldBe ParticipationPhase.Returning
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.completedTrips shouldBe 3
    rig.reports.count(_._1 == "civil_adhesion_accepted") shouldBe 1
  }

  it should "return without participating when the journey arrives after the event ends" in {
    val rig = make(config.copy(participationTick = 7L, eventEndTick = Some(15L),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled))))
    rig.wake(0L)
    runUntil(rig, 18L)
    rig.node shouldBe Some(2L)
    rig.civil.phase shouldBe ParticipationPhase.Returning
    rig.reports.exists { case (label, data) =>
      label == "civil_transition" && data.get("phase").contains("Present")
    } shouldBe false
    rig.reports.count(_._1 == "civil_arrived_after_event") shouldBe 1
    runUntil(rig, 2000L)
    rig.node shouldBe Some(3L)
    rig.completedTrips shouldBe 3
  }

  it should "keep eligible nonadherents on their original plan and persist independent adhesion state" in {
    val never = make(config.copy(adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(0), 42))))
    never.wake(0L)
    runUntil(never, 2000L)
    never.completedTrips shouldBe 1
    never.distance shouldBe 42.0
    never.civil.adhesionAcceptedTick shouldBe None

    val joins = make(config.copy(adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(1), 42))))
    joins.wake(0L)
    joins.civil.phase shouldBe ParticipationPhase.Outbound
    joins.civil.adhesionAcceptedTick shouldBe Some(0L)
    val state = joins.civil
    joins.restore(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(joins.checkpoint)))
    joins.civil shouldBe state
    runUntil(joins, 2000L)
    joins.completedTrips shouldBe 3
    joins.reports.count(_._1 == "civil_adhesion_accepted") shouldBe 1
  }

  it should "retry an unavailable return after arriving at a closed event without resuming remotely" in {
    val rig = make(config.copy(participationTick = 7L, eventEndTick = Some(15L),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled))), unreachable = Set((2L, 1L)))
    rig.wake(0L)
    runUntil(rig, 50L)
    rig.node shouldBe Some(2L)
    rig.completedTrips shouldBe 1
    rig.destroyed shouldBe false
    rig.reports.count(_._1 == "civil_return_unavailable") should be >= 2
    rig.reports.exists { case (label, data) =>
      label == "civil_transition" && data.get("phase").contains("Present")
    } shouldBe false
  }

  it should "compose scheduled adhesion with Lemos without requesting routine risk observations" in {
    val rig = make(config.copy(behavior = CivilBehaviorKind.Lemos2015, participationTick = 7L,
      environment = Some(CivilEnvironmentRef(500)),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled))))
    rig.wake(0L)
    rig.next shouldBe Some(7L)
    rig.civil.pendingPerception shouldBe None
    rig.wake(7L)
    rig.civil.phase shouldBe ParticipationPhase.Outbound
    rig.civil.pendingPerception shouldBe None
    rig.wake(8L)
    rig.wake(18L)
    rig.civil.phase shouldBe ParticipationPhase.Present
    rig.civil.pendingPerception should not be empty
  }

  it should "advance mobility after an observation when Lemos evaluates on every tick" in {
    import org.interscity.htc.model.civil.behavior.lemos.*
    import org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig
    val rig = make(config.copy(behavior = CivilBehaviorKind.Lemos2015, evaluationIntervalTicks = 1,
      participationTick = 7, environment = Some(CivilEnvironmentRef(500)),
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled)),
      lemos = LemosConfig(initialLegitimacy = 0, mode = LemosLegitimacyMode.None,
        individual = EpsteinConfig(hardship = Some(1), riskAversion = Some(0)))))
    rig.wake(0)
    runUntil(rig, 7)
    rig.wake(8)
    val pending = rig.civil.pendingPerception.get
    rig.reply(pending.requestId, CivilNeighborhoodObservation(8, 1, 0, 0, 0,
      Some(LemosObservation(LemosCounts(quiet = 1), LemosCounts(active = 1)))))
    rig.civil.pendingPerception shouldBe None
    rig.traveling shouldBe true
    rig.next shouldBe Some(18L)
    rig.wake(18)
    rig.node shouldBe Some(2L)
    rig.civil.phase shouldBe ParticipationPhase.Present
  }

}
