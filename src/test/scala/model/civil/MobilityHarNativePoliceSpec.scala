package org.interscity.htc.model.civil

import org.apache.pekko.actor.{Actor, ActorSystem, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.coupling.mobility.mobility.Police
import org.interscity.htc.model.civil.behavior.har.HarMode
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.mobility.entity.state.PersonState
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MobilityHarNativePoliceSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("MobilityHarNativePoliceSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:native-har", SpatialGrid(Point2(0, 0), 1),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 8, 3)))))
  private val visionTopologyConfig = SpatialLinkConfig("native-har", SpatialTopologyResources.sha256(topology.definition))
  private val target = CivilEntityRef(90, CivilActorClasses.civilian("mobility"))
  private val body = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(CivilActorClasses.police("mobility")), 1),
    PedestrianFootprint(Pose2(Point2(0.5, 0.5))))
  private val targetBody = SpatialPlacement(SpatialEntityRef(StringUtil.getModelClassName(target.classType), 90),
    PedestrianFootprint(Pose2(Point2(1.5, 0.5))))
  private class Rig(impact: Boolean = false) {
    val probe = TestProbe()
    val sent = mutable.ArrayBuffer.empty[AnyRef]
    class Officer extends Police(Properties(entityId = "1", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      state = PersonState(civilPolice = Some(PoliceState(PoliceConfig(har = Some(HarPoliceConfig(
        CivilEntityRef(1000, CivilActorClasses.PoliceTeam), nativePerception = true)), harImpact = Option.when(impact)(HarImpactConfig(1))))),
        spatialActivityHold = Some(SpatialActivityHold(domain, 1, body)), spatialVision = Some(SpatialVisionConfig(visionTopologyConfig, 3)))
      override protected def perceptionTopology(c: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit = sent += data
      override protected def report(data: Any, label: String): Unit = ()
      def init(): Unit = onFinishInitialize()
      def data: PersonState = state
      def input(data: AnyRef, id: Long, cls: String): Unit = {
        currentTick = 5
        actInteractWith(ActorInteractionEvent(5, 5, id, cls, "", cls, data = data, resourceId = "test"))
      }
      def snapshot(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val officer = TestActorRef[Officer](Props(new Officer), parent, "1").underlyingActor
    officer.init()
    def request(id: Long = 1000): Unit = officer.input(HarObserveOfficer(4), id, CivilActorClasses.PoliceTeam)
    def spatial(id: Long = 10, seq: Long = 0): Unit = {
      val query = sent.collect { case q: SpatialDomainObservationRequest => q }.head
      officer.input(SpatialDomainObservationReply(query.observationId, seq, domain, 4, SpatialObservationStatus.Complete,
        Vector(body, targetBody)), id, "mobility.actor.Node")
    }
    def signal(id: Long = 90, seq: Long = 0): Unit = officer.input(
      HarCivilSignalReply(seq, 4, target, HarCivilSignalStatus.Complete, Some(HarMode.Violent), Some(7)), id, target.classType)
  }
  "Native HAR police actor" should "restore both query stages, authenticate replies, and publish exactly one observation" in {
    val r = new Rig
    r.request()
    r.officer.snapshot()
    r.spatial(999); r.spatial(seq = 99)
    r.sent.count(_.isInstanceOf[HarObserveCivilSignal]) shouldBe 0
    r.spatial()
    r.sent.count(_.isInstanceOf[HarObserveCivilSignal]) shouldBe 1
    r.officer.snapshot()
    r.signal(999); r.signal(seq = 99)
    r.sent.count(_.isInstanceOf[HarOfficerObservationReply]) shouldBe 0
    r.signal()
    val reply = r.sent.collect { case x: HarOfficerObservationReply => x }.head
    reply.status shouldBe HarSampleStatus.Complete
    reply.observation.get.targets.head.target shouldBe target
    reply.observation.get.targets.head.position shouldBe Point2(1.5, 0.5)
    r.signal(); r.spatial()
    r.sent.count(_.isInstanceOf[HarOfficerObservationReply]) shouldBe 1
  }
  it should "restore a physical impact, authenticate domain evidence and keep the police body after a hit" in {
    val r = new Rig(impact = true)
    val command = HarPhysicalAttack(1, 4, Point2(0.5, 0.5), 1, 1)
    r.officer.input(command, target.id, target.classType)
    r.officer.snapshot()
    val query = r.sent.collect { case q: SpatialDomainObservationRequest => q }.last
    val reply = SpatialDomainObservationReply(query.observationId, 0, domain, 4, SpatialObservationStatus.Complete,
      Vector(body, targetBody))
    r.officer.input(reply, 999, "mobility.actor.Node")
    r.officer.input(reply.copy(requestSeq = 99), 10, "mobility.actor.Node")
    r.officer.data.civilPolice.get.harImpact.totalDamage shouldBe 0
    r.officer.input(reply, 10, "mobility.actor.Node")
    r.officer.data.civilPolice.get.harImpact.totalDamage shouldBe 1
    r.officer.data.spatialActivityHold should not be empty
    r.officer.input(reply, 10, "mobility.actor.Node")
    r.officer.input(command, target.id, target.classType)
    r.officer.data.civilPolice.get.harImpact.totalDamage shouldBe 1
    r.sent.collect { case q: HarPhysicalAttackReply => q.result }.toVector shouldBe Vector(HarAttackResult.Hit, HarAttackResult.Hit)
    r.sent.count(_.isInstanceOf[CancelSpatialWalk]) shouldBe 0
  }
  it should "reply immediately to another team without querying physical domains" in {
    val r = new Rig
    r.request(999)
    r.sent.collect { case x: HarOfficerObservationReply => x.status } shouldBe Seq(HarSampleStatus.Invalid)
    r.sent.count(_.isInstanceOf[SpatialDomainObservationRequest]) shouldBe 0
  }
}
