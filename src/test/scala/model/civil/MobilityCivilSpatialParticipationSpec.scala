package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.coupling.mobility.mobility.Civilian
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinConfig
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilityCivilSpatialParticipationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilityCivilSpatialParticipationSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domains = Vector(SpatialDomainRef(SpatialDomainKind.Node, 10),
    SpatialDomainRef(SpatialDomainKind.Link, 1), SpatialDomainRef(SpatialDomainKind.Node, 20))
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:civil-route",
    SpatialGrid(Point2(0, 0), 1), Vector(
      SpatialSurface("home", domains(0), ConvexArea.rectangle(0, 0, 2, 3)),
      SpatialSurface("road", domains(1), ConvexArea.rectangle(2, 0, 6, 3)),
      SpatialSurface("site", domains(2), ConvexArea.rectangle(6, 0, 8, 3)))))
  private val spatialConfig = SpatialLinkConfig("civilroute", SpatialTopologyResources.sha256(topology.definition))

  private class Rig(planned: Boolean = true, local: Boolean = false, returnAvailable: Boolean = true, motion: Option[CivilSiteMotionConfig] = None, har: Boolean = false) {
    var tick = 0L
    val probe = TestProbe()
    val queue = mutable.Queue.empty[(Long, String, Long, String, AnyRef)]
    val spaces = mutable.Map.from(domains.map(_ -> SpatialLinkState(spatialConfig)))
    val reports = mutable.ArrayBuffer.empty[(String, Map[String, Any])]
    val civilConfig = CivilConfig(enabled = true, behavior = if (har) CivilBehaviorKind.Scheduled else CivilBehaviorKind.Epstein,
      plannedParticipation = planned, participationTick = 0, destinationNodeId = Some(if (local) 10 else 20),
      participationDurationTicks = if (motion.nonEmpty) 12 else 4, evaluationEndTick = 20, evaluationIntervalTicks = 3,
      keepAliveAfterPlan = false, environment = Some(CivilEnvironmentRef(500)),
      harRuntime = Option.when(har)(HarRuntimeConfig(2.3, org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula.Continuous,
        endTick = 100, individual = org.interscity.htc.model.civil.behavior.har.HarConfig(grievance = Some(1), riskAversion = Some(0), violenceThreshold = 0.2))),
      epstein = EpsteinConfig(hardship = Some(1), riskAversion = Some(0)),
      spatialWalking = Some(CivilSpatialConfig(spatialConfig,
        linkAliases = if (returnAvailable) Vector(CivilSpatialLinkAlias(2, 1)) else Vector.empty, siteMotion = motion)))
    class Person extends Civilian(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      var next: Option[Long] = None
      var destroyed = false
      override protected def perceptionTopology(c: SpatialLinkConfig): SpatialTopology = topology
      override protected def civilSpatialTopology(config: SpatialLinkConfig): SpatialTopology = topology
      override protected lazy val walkingHandler = new org.interscity.htc.model.mobility.support.person.PersonWalkingTripHandler(
        getEntityId, (_, _) => (), _ => (), _ => (), _ => Some(6.0),
        (origin, destination) => Some(6.0 -> mutable.Queue((if (origin == 10) 1L else 2L) -> destination)))
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        queue.enqueue((100, "civil.coupling.mobility.mobility.Civilian", id, shard, data))
      override protected def report(data: Any, label: String): Unit = data match {
        case value: Map[?, ?] => reports += ((label, value.asInstanceOf[Map[String, Any]]))
        case _ => ()
      }
      override protected def onFinishSpontaneous(at: Option[Tick], destruct: Boolean): Unit = {
        next = at; destroyed = destruct; super.onFinishSpontaneous(at, destruct)
      }
      def init(): Unit = {
        state = PersonState(originalPlan = List(Activity("home", 10, AtTick(90)), Activity("work", 10, AtTick(100))),
          civil = Some(CivilState(civilConfig)), scheduleAlreadyTruncated = true,
          spatialVision = Option.when(har)(SpatialVisionConfig(spatialConfig)))
        onFinishInitialize()
      }
      def data: PersonState = state
      def wake(): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def input(source: Long, shard: String, data: AnyRef): Unit = {
        currentTick = tick
        actInteractWith(ActorInteractionEvent(tick, tick, source, shard, "", shard, data = data, resourceId = "test"))
      }
      def snapshot: MigrationSnapshot = buildMigrationSnapshot()
      def restore(saved: MigrationSnapshot): Unit = applyMigrationSnapshot(saved)
    }
    val parent = TestActorRef[Actor](Props.empty)
    val person = TestActorRef[Person](Props(new Person), parent, "100").underlyingActor
    val handlers = domains.map { domain =>
      domain -> new SpatialLinkWalkingHandler(() => spaces.get(domain), value => spaces(domain) = value,
        () => domain.id, () => (10L, 20L), () => tick, _ => topology,
        (id, shard, data, _) => queue.enqueue((domain.id, s"mobility.actor.${domain.kind}", id, shard, data)),
        _ => (), (_, _) => (), domainFn = Some(() => domain), domainShardFn = d => s"mobility.actor.${d.kind}")
    }.toMap
    person.init()
    def deliver(): Unit = {
      var count = 0
      while (queue.nonEmpty && count < 1000) {
        val (source, sourceShard, target, targetShard, data) = queue.dequeue()
        data match {
          case request: ObserveCivilNeighborhood => person.input(500, CivilActorClasses.Environment,
            CivilNeighborhoodObserved(request.requestId, 0, CivilNeighborhoodObservation(tick, request.nodeId, 0, 0, 0)))
          case _: CivilPresenceChanged => ()
          case other if target == 100 => person.input(source, sourceShard, other)
          case query: SpatialDomainObservationRequest =>
            val domain = domains.find(d => d.id == target && targetShard.endsWith(d.kind.toString)).get
            person.input(domain.id, s"mobility.actor.${domain.kind}", SpatialPerception.domainReply(
              spaces.get(domain), domain, query, 0, tick))
          case command: SpatialWalkCommand =>
            val domain = domains.find(d => d.id == target && targetShard.endsWith(d.kind.toString)).get
            handlers(domain).receive(ActorInteractionEvent(tick, tick, source, sourceShard, "", sourceShard,
              data = data, resourceId = "test"), command)
          case message: SpatialTransferMessage =>
            val domain = domains.find(d => d.id == target && targetShard.endsWith(d.kind.toString)).get
            handlers(domain).receiveTransfer(ActorInteractionEvent(tick, tick, source, sourceShard, "", sourceShard,
              data = data, resourceId = "test"), message)
          case _ => ()
        }
        count += 1
      }
      require(count < 1000)
    }
    def step(at: Long): Unit = {
      tick = at
      if (!person.destroyed && (at == 0 || person.next.exists(_ <= at))) person.wake()
      deliver()
      domains.foreach(d => handlers(d).onTick())
      deliver()
      handlers.values.foreach(_.validate())
    }
    def run(until: Long): Unit = for (at <- tick + 1 to until) step(at)
    def checkpointAndRestore(): Unit = {
      val next = person.next
      val saved = JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(person.snapshot))
      domains.foreach(d => spaces(d) = JsonUtil.fromJson[SpatialLinkState](JsonUtil.toJson(spaces(d))))
      person.restore(saved)
      person.next = next
    }
  }

  "mobility physical civil participation" should "travel from a remote origin, occupy the site and return before restoring the routine" in {
    val rig = new Rig
    rig.step(0)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Outbound
    rig.person.data.currentPhysicalNodeId shouldBe Some(10L)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 30) rig.step(rig.tick + 1)
    rig.person.data.currentPhysicalNodeId shouldBe Some(20L)
    rig.person.data.spatialActivityHold should not be empty
    rig.spaces(domains(2)).records.head.status shouldBe SpatialWalkStatus.Holding
    rig.spaces(domains(2)).snapshot.placements.size shouldBe 1
    rig.person.data.totalDistanceTraveled shouldBe 6.0
    rig.checkpointAndRestore()
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.person.data.currentPhysicalNodeId shouldBe Some(10L)
    rig.person.data.totalDistanceTraveled shouldBe 12.0
    rig.person.data.spatialActivityHold shouldBe None
    rig.spaces.values.flatMap(_.snapshot.placements) shouldBe empty
    rig.run(101)
    rig.person.destroyed shouldBe true
  }

  it should "run the HAR core only during physical participation and preserve its deadline and return route" in {
    val rig = new Rig(har = true)
    rig.step(0)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 30) rig.step(rig.tick + 1)
    val arrival = rig.tick
    val deadline = rig.person.data.civil.get.presentUntilTick
    rig.checkpointAndRestore()
    rig.run(deadline.get - 1)
    rig.person.data.civil.get.presentUntilTick shouldBe deadline
    rig.reports.exists(_._1 == "har_runtime_step") shouldBe true
    rig.person.data.civil.get.harState.get.mode shouldBe org.interscity.htc.model.civil.behavior.har.HarMode.Violent
    rig.reports.filter(_._1 == "har_runtime_step").forall(_._2("tick").asInstanceOf[Long] > arrival) shouldBe true
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.person.data.totalDistanceTraveled shouldBe 12.0
    rig.person.data.civil.get.harRuntime.phase shouldBe HarRuntimePhase.Completed
    rig.spaces.values.flatMap(_.snapshot.placements) shouldBe empty
  }

  it should "use an Epstein adhesion decision before starting the same physical activity sequence" in {
    val rig = new Rig(planned = false)
    rig.step(0)
    rig.reports.exists(_._1 == "civil_epstein_decision") shouldBe true
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.person.data.totalDistanceTraveled shouldBe 12.0
  }

  it should "allocate physical space even for a participant already at the site's node" in {
    val rig = new Rig(local = true)
    rig.step(0)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 10) rig.step(rig.tick + 1)
    rig.spaces(domains(0)).snapshot.placements.size shouldBe 1
    rig.person.data.totalDistanceTraveled shouldBe 0.0
    rig.run(30)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.spaces.values.flatMap(_.snapshot.placements) shouldBe empty
  }

  it should "preserve the occupied site and suspended routine if the physical return route is unavailable" in {
    val rig = new Rig(returnAvailable = false)
    rig.step(0); rig.run(50)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Present
    rig.person.data.civilContinuation should not be empty
    rig.spaces(domains(2)).snapshot.placements.size shouldBe 1
    rig.reports.exists(_._1 == "civil_return_unavailable") shouldBe true
  }
  it should "move within the activity without resetting its deadline or suspended routine, including a pending-move restore" in {
    val rig = new Rig(motion = Some(CivilSiteMotionConfig(Vector(Point2(6.5, 1.5), Point2(6.5, 2.5)))))
    rig.step(0)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 30) rig.step(rig.tick + 1)
    val deadline = rig.person.data.civil.get.presentUntilTick
    val routine = rig.person.data.civilContinuation
    val originalActivity = rig.person.data.cursor.executed
    rig.step(rig.tick + 1)
    rig.person.data.civil.get.pendingSiteMotion should not be empty
    rig.checkpointAndRestore()
    rig.step(rig.tick + 1)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Present
    rig.person.data.civil.get.presentUntilTick shouldBe deadline
    rig.person.data.civilContinuation shouldBe routine
    rig.person.data.cursor.executed shouldBe originalActivity
    rig.person.data.spatialActivityHold.get.placement.footprint.pose.position shouldBe Point2(6.5, 1.5)
    rig.run(deadline.get - 1)
    rig.person.data.civil.get.siteMotionIndex shouldBe 2L
    rig.person.data.civil.get.pendingSiteMotion shouldBe None
    rig.person.data.spatialActivityHold.get.placement.footprint.pose.position shouldBe Point2(6.5, 2.5)
    rig.person.data.civil.get.presentUntilTick shouldBe deadline
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.person.data.currentPhysicalNodeId shouldBe Some(10L)
    rig.person.data.totalDistanceTraveled shouldBe 14.0
    rig.spaces.values.flatMap(_.snapshot.placements) shouldBe empty
  }

  it should "keep its actual position after a rejected local motion and still begin returning at the activity deadline" in {
    val rig = new Rig(motion = Some(CivilSiteMotionConfig(Vector(Point2(4.5, 1.5)))))
    rig.step(0)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 30) rig.step(rig.tick + 1)
    val deadline = rig.person.data.civil.get.presentUntilTick.get
    val position = rig.person.data.spatialActivityHold.get.placement.footprint.pose.position
    rig.run(deadline - 1)
    rig.person.data.civil.get.siteMotionIndex shouldBe 0L
    rig.person.data.spatialActivityHold.get.placement.footprint.pose.position shouldBe position
    rig.reports.exists { case (label, data) => label == "civil_site_move_result" && data("status") == "InvalidRoute" } shouldBe true
    rig.run(deadline + 1)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Returning
    rig.person.data.civil.get.nextSiteMoveTick shouldBe None
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
    rig.person.data.totalDistanceTraveled shouldBe 12.0
  }

  it should "begin returning at the original deadline when the final movement reply arrives on that boundary" in {
    val rig = new Rig(motion = Some(CivilSiteMotionConfig(Vector(Point2(7.5, 1.5)), loop = true)))
    rig.step(0)
    while (rig.person.data.civil.get.phase != ParticipationPhase.Present && rig.tick < 30) rig.step(rig.tick + 1)
    val deadline = rig.person.data.civil.get.presentUntilTick.get
    rig.run(deadline)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Returning
    rig.person.data.civil.get.pendingSiteMotion shouldBe None
    rig.reports.collectFirst { case ("civil_transition", data) if data("phase") == "Returning" => data("tick") } shouldBe Some(deadline)
    rig.run(85)
    rig.person.data.civil.get.phase shouldBe ParticipationPhase.Completed
  }

}
