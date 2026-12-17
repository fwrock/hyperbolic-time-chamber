package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class HarAttackSpec extends AnyFlatSpec with Matchers {
  private val domain = SpatialDomainRef(SpatialDomainKind.Node, 10)
  private val topo = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:impact", SpatialGrid(Point2(0, 0), 0.25),
    Vector(SpatialSurface("site", domain, ConvexArea.rectangle(0, 0, 4, 4)))))
  private val config = org.interscity.htc.model.spatial.walking.SpatialLinkConfig("impact", "a" * 64)
  private val attacker = CivilEntityRef(1, CivilActorClasses.civilian("hybrid"))
  private val target = CivilEntityRef(2, CivilActorClasses.DamageableItem)
  private val command = HarPhysicalAttack(1, 3, Point2(0.5, 0.5), 1, 2)
  private def body(r: CivilEntityRef, x: Double, y: Double = 0.5) = SpatialPlacement(SpatialEntityRef(r.classType, r.id), PedestrianFootprint(Pose2(Point2(x, y))))
  private class Rig extends HarImpactPort {
    var config: Option[HarImpactConfig] = Some(HarImpactConfig(1))
    var hits = HarImpactState()
    def updateHits(s: HarImpactState): Unit = hits = s
    var tick = 4L
    def selfEntity = SpatialEntityRef(target.classType, target.id)
    var available = true
    def vision = Some(SpatialVisionConfig(HarAttackSpec.this.config, 1))
    def topology = topo
    val queries = mutable.Buffer.empty[SpatialDomainObservationRequest]
    val replies = mutable.Buffer.empty[HarPhysicalAttackReply]
    var damage = 0.0
    def query(d: SpatialDomainRef, q: SpatialDomainObservationRequest): Unit = { queries += q; () }
    def reply(route: HarImpactRoute, r: HarPhysicalAttackReply): Unit = { replies += r; () }
    def damaged(amount: Double): Unit = damage += amount
    def report(data: Map[String, Any], label: String): Unit = ()
    val h = new HarImpactHandler(this)
    def respond(placements: Vector[SpatialPlacement] = Vector(body(target, 0.5), body(attacker, 0.75))): Unit = {
      val q = queries.last
      h.domainReplied(SpatialDomainObservationReply(q.observationId, 0, domain, 3, SpatialObservationStatus.Complete, placements))
    }
  }
  "HAR physical impacts" should "verify both past bodies, restore reply obligations and apply repeated requests exactly once" in {
    val r = new Rig
    r.h.requested(attacker, command, 11); r.damage shouldBe 0
    r.h.requested(attacker, command, 12)
    r.queries.size shouldBe 1
    r.hits = JsonUtil.fromJson[HarImpactState](JsonUtil.toJson(r.hits))
    r.respond()
    r.damage shouldBe 2
    r.replies.map(_.requestSeq) shouldBe Seq(11L, 12L)
    r.replies.map(_.result).toSet shouldBe Set(HarAttackResult.Hit)
    r.h.requested(attacker, command, 13)
    r.damage shouldBe 2
    r.replies.last.requestSeq shouldBe 13
    r.h.requested(attacker, command.copy(damage = 3), 14)
    r.replies.last.result shouldBe HarAttackResult.Stale
  }
  it should "reject absent or moved attackers and never accept a fabricated target position" in {
    val absent = new Rig; absent.h.requested(attacker, command, 1); absent.respond(Vector(body(target, 0.5)))
    absent.replies.last.result shouldBe HarAttackResult.OutOfRange
    absent.damage shouldBe 0
    val fake = new Rig; fake.h.requested(attacker, command, 1); fake.respond(Vector(body(target, 1), body(attacker, 0.75)))
    fake.replies.last.result shouldBe HarAttackResult.Unavailable
    fake.damage shouldBe 0
    val far = new Rig; far.h.requested(attacker, command, 1); far.respond(Vector(body(target, 0.5), body(attacker, 2)))
    far.replies.last.result shouldBe HarAttackResult.OutOfRange
  }
  it should "answer disabled, non-civil, stale and excessive-range requests without starting a query" in {
    val r = new Rig; r.config = None; r.h.requested(attacker, command, 1)
    r.replies.last.result shouldBe HarAttackResult.Disabled
    r.config = Some(HarImpactConfig(1))
    r.h.requested(target, command, 2); r.replies.last.result shouldBe HarAttackResult.Invalid
    r.h.requested(attacker, command.copy(asOfTick = 2), 3); r.replies.last.result shouldBe HarAttackResult.Invalid
    r.h.requested(attacker, command.copy(rangeMeters = 2), 4); r.replies.last.result shouldBe HarAttackResult.Invalid
    r.queries shouldBe empty
  }
  it should "bound concurrent requests and finish queued observations after a target becomes unavailable" in {
    val r = new Rig; r.config = Some(HarImpactConfig(1, maxPending = 1))
    r.h.requested(attacker, command, 1)
    r.h.requested(attacker.copy(id = 3), command, 2); r.replies.last.result shouldBe HarAttackResult.BudgetExceeded
    r.available = false; r.respond()
    r.replies.last.result shouldBe HarAttackResult.Disabled
    r.hits.pending shouldBe empty
    r.damage shouldBe 0
  }
  "HAR attack selection" should "use the article utility and count only intentions of visible violent peers" in {
    val officer = CivilEntityRef(4, CivilActorClasses.police("hybrid"))
    val peer = attacker.copy(id = 5)
    val seen = SpatialObservation(1, 3, SpatialObservationStatus.Complete, Point2(0.5, 0.5),
      Vector(body(target, 1.5), body(officer, -0.5), body(peer, 1)))
    val signals = Vector(HarCivilSignalReply(1, 3, peer, HarCivilSignalStatus.Complete, Some(HarMode.Violent), Some(1),
      Some(HarSocialSignal(attackTarget = Some(officer)))))
    val ranked = HarAttackPolicy.candidates(seen, signals)
    ranked.head.entity shouldBe officer
    ranked.head.utility shouldBe (math.log(3) / math.log(2) +- 1e-12)
    HarAttackPolicy.candidates(seen.copy(visible = seen.visible.filterNot(_.entity.id == peer.id)), signals)
      .map(_.utility) shouldBe Vector(1.0, 1.0)
  }
  it should "charge a confirmed attack once, keep rejected hits free and keep the intention while approaching" in {
    val cfg = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, attack = Some(HarAttackConfig(1, 2, 0.25)),
      initialMode = HarMode.Violent, individual = HarConfig(initialEnergy = 1.5))
    class AttackRig extends HarAttackPort {
      var civil = CivilState(CivilConfig(harRuntime = Some(cfg))).initialized(1).copy(harRuntime =
        HarRuntimeState(HarRuntimePhase.Running, lastWakeTick = 4, attackCandidates = Vector(HarAttackCandidate(target, command.targetPosition, 1))))
      def updateCivil(s: CivilState): Unit = civil = s
      def tick = 4L
      var origin = Some(Point2(0.75, 0.5))
      def available = true
      val requests = mutable.Buffer.empty[HarAttackPending]
      def request(p: HarAttackPending): Unit = { requests += p; () }
      def report(data: Map[String, Any], label: String): Unit = ()
      val h = new HarAttackHandler(this)
    }
    val r = new AttackRig
    r.h.attempt() shouldBe true
    r.civil.harState.get.energy shouldBe 1.5
    r.civil = JsonUtil.fromJson[CivilState](JsonUtil.toJson(r.civil))
    r.h.attempt() shouldBe true
    r.requests.size shouldBe 1
    r.h.replied(HarPhysicalAttackReply(0, 1, 3, HarAttackResult.Hit))
    r.civil.harState.get.energy shouldBe 0.5
    r.h.attempt() shouldBe false
    val rejected = new AttackRig; rejected.h.attempt(); rejected.h.replied(HarPhysicalAttackReply(0, 1, 3, HarAttackResult.OutOfRange))
    rejected.civil.harState.get.energy shouldBe 1.5
    val far = new AttackRig; far.origin = Some(Point2(3, 0.5))
    far.h.attempt() shouldBe false
    far.civil.harAttack.target shouldBe Some(target)
    far.requests shouldBe empty
  }
}
