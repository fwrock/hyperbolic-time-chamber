package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarNativePerceptionSpec extends AnyFlatSpec with Matchers {
  private val team = CivilEntityRef(1000, CivilActorClasses.PoliceTeam)
  private val officer = CivilEntityRef(1, CivilActorClasses.police("hybrid"))
  private val citizen = CivilEntityRef(90, CivilActorClasses.civilian("hybrid"))
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:native-har", SpatialGrid(Point2(0, 0), 1),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 8, 3)))))
  private val config = SpatialLinkConfig("native-har", SpatialTopologyResources.sha256(topology.definition))
  private def placement(ref: CivilEntityRef, x: Double) = SpatialPlacement(
    SpatialEntityRef(StringUtil.getModelClassName(ref.classType), ref.id), PedestrianFootprint(Pose2(Point2(x, 0.5))))
  private val body = placement(officer, 0.5)
  private def civil = CivilState(config = CivilConfig(harPerception = Some(HarCivilPerceptionConfig(7))),
    harState = Some(HarInitialization.initialize(HarConfig(), 90).copy(mode = HarMode.Violent)))

  "Native HAR civil signals" should "serve the previous tick across mode changes, same-tick updates and bounded history restore" in {
    var s = HarCivilSignals.refresh(civil, 0)
    s = HarCivilSignals.refresh(s.copy(harState = s.harState.map(_.copy(mode = HarMode.Peaceful))), 5)
    HarCivilSignals.reply(s, citizen, officer, HarObserveCivilSignal(4), 1, 5).mode shouldBe Some(HarMode.Violent)
    s = HarCivilSignals.refresh(s.copy(harState = s.harState.map(_.copy(mode = HarMode.Retreat))), 5)
    s = JsonUtil.fromJson[CivilState](JsonUtil.toJson(s))
    HarCivilSignals.reply(s, citizen, officer, HarObserveCivilSignal(5), 1, 6).mode shouldBe Some(HarMode.Retreat)
    val claim = HarCaptureClaim(team, CivilEntityRef(10001, CivilActorClasses.ArrestTeam), 1,
      HarDetectedTarget(citizen, Point2(1.5, 0.5), HarMode.Violent, 7), Vector(HarTeamMember(officer, Point2(0.5, 0.5))))
    s = HarCivilSignals.refresh(s.copy(harCapture = s.harCapture.copy(captured = Some(claim))), 6)
    HarCivilSignals.reply(s, citizen, officer, HarObserveCivilSignal(5), 1, 6).mode shouldBe Some(HarMode.Retreat)
    HarCivilSignals.reply(s, citizen, officer, HarObserveCivilSignal(6), 1, 7).status shouldBe HarCivilSignalStatus.Removed
    HarCivilSignals.reply(s, citizen, officer, HarObserveCivilSignal(4), 1, 5).status shouldBe HarCivilSignalStatus.Unavailable
    s.harSignalHistory.size shouldBe 2
  }
  it should "distinguish ordinary civilians, missing HAR state, invalid source and a future query" in {
    HarCivilSignals.reply(CivilState(), citizen, officer, HarObserveCivilSignal(4), 1, 5).status shouldBe HarCivilSignalStatus.NotHar
    val missing = HarCivilSignals.refresh(civil.copy(harState = None), 0)
    HarCivilSignals.reply(missing, citizen, officer, HarObserveCivilSignal(4), 1, 5).status shouldBe HarCivilSignalStatus.Unavailable
    HarCivilSignals.reply(civil, citizen, team, HarObserveCivilSignal(4), 1, 5).status shouldBe HarCivilSignalStatus.Invalid
    HarCivilSignals.reply(civil, citizen, officer, HarObserveCivilSignal(5), 1, 5).status shouldBe HarCivilSignalStatus.Invalid
  }
  private class Rig(limit: Int = 256) extends HarPolicePerceptionPort {
    var police = PoliceState(PoliceConfig(har = Some(HarPoliceConfig(team, nativePerception = true, maxObservedCivilians = limit))))
    def updatePolice(s: PoliceState): Unit = police = s
    def tick: Long = 5
    def selfRef: CivilEntityRef = officer
    def vision: Option[SpatialVisionConfig] = Some(SpatialVisionConfig(config, 3))
    def origin: Option[Point2] = Some(Point2(0.5, 0.5))
    def topology: SpatialTopology = HarNativePerceptionSpec.this.topology
    val queries = mutable.Buffer.empty[SpatialDomainObservationRequest]
    val signals = mutable.Buffer.empty[CivilEntityRef]
    val replies = mutable.Buffer.empty[HarOfficerObservationReply]
    def queryDomain(query: SpatialDomainObservationRequest, domain: SpatialDomainRef): Unit = { queries += query; () }
    def queryCivilian(target: CivilEntityRef, query: HarObserveCivilSignal): Unit = { signals += target; () }
    def reply(team: CivilEntityRef, reply: HarOfficerObservationReply): Unit = { replies += reply; () }
    def report(data: Map[String, Any], label: String): Unit = ()
    val handler = new HarPolicePerceptionHandler(this)
    def restore(): Unit = police = JsonUtil.fromJson[PoliceState](JsonUtil.toJson(police))
    def spatial(values: Vector[SpatialPlacement], status: SpatialObservationStatus = SpatialObservationStatus.Complete): Unit = {
      val query = queries.head
      handler.domainReplied(SpatialDomainObservationReply(query.observationId, 0, domain, 4, status, values))
    }
  }
  "Native HAR officer perception" should "authenticate the team and assemble one frame from physical visibility and live civilian replies across restore" in {
    val r = new Rig
    r.handler.requested(citizen, HarObserveOfficer(4), 0)
    r.replies.last.status shouldBe HarSampleStatus.Invalid
    r.handler.requested(team, HarObserveOfficer(4), 1)
    r.restore()
    r.spatial(Vector(body, placement(citizen, 1.5)))
    r.signals shouldBe Seq(citizen)
    r.replies.size shouldBe 1
    r.restore()
    r.handler.civilianReplied(HarCivilSignalReply(0, 4, citizen, HarCivilSignalStatus.Complete, Some(HarMode.Violent), Some(7)))
    val seen = r.replies.last.observation.get
    seen.fromTick shouldBe 4
    seen.untilTick shouldBe 4
    seen.targets.head.position shouldBe Point2(1.5, 0.5)
    seen.targets.head.resistance shouldBe 7
    r.police.harPerception.pending shouldBe None
  }
  it should "treat missing state or spatial history as unavailable instead of an empty successful frame" in {
    val r = new Rig
    r.handler.requested(team, HarObserveOfficer(4), 1)
    r.spatial(Vector(body, placement(citizen, 1.5)))
    r.handler.civilianReplied(HarCivilSignalReply(0, 4, citizen, HarCivilSignalStatus.Unavailable))
    r.replies.last.status shouldBe HarSampleStatus.Unavailable
    val missing = new Rig
    missing.handler.requested(team, HarObserveOfficer(4), 1)
    missing.spatial(Vector.empty, SpatialObservationStatus.HistoryUnavailable)
    missing.replies.last.status shouldBe HarSampleStatus.Unavailable
    missing.signals shouldBe empty
  }
  it should "reject an invalid observer or detection budget and omit non-HAR civilians and invisible identities" in {
    val overflow = new Rig(1)
    overflow.handler.requested(team, HarObserveOfficer(4), 1)
    overflow.spatial(Vector(body, placement(citizen, 1.5), placement(citizen.copy(id = 91), 2.5)))
    overflow.replies.last.status shouldBe HarSampleStatus.Unavailable
    overflow.signals shouldBe empty
    val invalid = new Rig
    invalid.handler.requested(team, HarObserveOfficer(4), 1)
    invalid.spatial(Vector(placement(citizen, 1.5)))
    invalid.replies.last.status shouldBe HarSampleStatus.Unavailable
    val ordinary = new Rig
    ordinary.handler.requested(team, HarObserveOfficer(4), 1)
    ordinary.spatial(Vector(body, placement(citizen, 1.5), placement(citizen.copy(id = 91), 6.5)))
    ordinary.signals shouldBe Seq(citizen)
    ordinary.handler.civilianReplied(HarCivilSignalReply(0, 4, citizen, HarCivilSignalStatus.NotHar))
    ordinary.replies.last.observation.get.targets shouldBe empty
  }
  "Native HAR team round" should "defer a worker sample that arrives before the team's own wake and finish after every officer responds" in {
    val roster = Vector(HarTeamMember(officer, Point2(0.5, 0.5)))
    val target = HarDetectedTarget(citizen, Point2(1.5, 0.5), HarMode.Violent, 7)
    val claim = HarCaptureClaim(team, CivilEntityRef(10001, CivilActorClasses.ArrestTeam), 1, target, roster)
    var s = PoliceTeamState(endTick = 20, registry = CivilEnvironmentRef(500), members = roster,
      captureActorIdBase = 10000, membersPerCapture = 1, registered = true, physicalOrders = true,
      nativePerception = true, missions = Vector(HarTeamMission(claim)))
    val asks = mutable.Buffer.empty[HarObserveOfficer]
    val replies = mutable.Buffer.empty[HarCaptureSampleReply]
    var completed = 0
    val h = new HarTeamPerceptionHandler(() => s, value => s = value, () => 5,
      (_, q) => { asks += q; () }, (_, r) => { replies += r; () }, () => completed += 1, (_, _) => ())
    h.requested(claim.worker, HarCaptureSampleRequest(1, 4), 10) shouldBe true
    h.begin() shouldBe true
    asks.size shouldBe 1
    s = JsonUtil.fromJson[PoliceTeamState](JsonUtil.toJson(s))
    h.observed(officer, HarOfficerObservationReply(0, 4, HarSampleStatus.Complete,
      Some(HarOfficerObservation(officer, 4, 4, Point2(0.5, 0.5), Vector(target)))))
    replies.last.status shouldBe HarSampleStatus.Complete
    replies.last.requestSeq shouldBe 10
    s.deferredSamples shouldBe empty
    completed shouldBe 1
    h.begin() shouldBe false
    h.requested(claim.worker, HarCaptureSampleRequest(1, 4), 11) shouldBe false
  }
}
