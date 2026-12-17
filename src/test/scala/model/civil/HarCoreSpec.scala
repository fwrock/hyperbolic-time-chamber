package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.CivilEntityRef
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class HarCoreSpec extends AnyFlatSpec with Matchers {
  private val officer = CivilEntityRef(10, "civil.Police")
  private val other = CivilEntityRef(11, "civil.Police")
  private val config = HarConfig(grievance = Some(0), riskAversion = Some(0), neuroticism = Some(0.5))
  private def initial(c: HarConfig = config) = HarInitialization.initialize(c, 100)
  private def event(kind: HarEventKind, id: String = "event") = HarPoliceEvent(id, kind, Some(officer))
  private def step(s: HarState, f: HarFrame): HarState = HarCore.step(s, f).toOption.get

  for (mode <- HarMode.values; kind <- HarEventKind.values) {
    "HAR Table 1" should s"appraise $kind in $mode without borrowing the later VEP rules" in {
      val expected = if (mode == HarMode.Retreat) Vector(HarEmotionKind.FearConfirmed)
      else if (mode == HarMode.Peaceful && (kind == HarEventKind.FeelingArrested || kind == HarEventKind.BeingArrested))
        Vector(HarEmotionKind.FearConfirmed, HarEmotionKind.Anger)
      else if (mode == HarMode.Violent && kind == HarEventKind.BeingArrested) Vector(HarEmotionKind.FearConfirmed)
      else Vector(HarEmotionKind.Fear)
      HarAppraisal.emotions(mode, kind) shouldBe expected
    }
  }

  "HAR Algorithm 1" should "preserve the priority of violent activation over confirmed fear and its strict boundaries" in {
    val beliefs = HarBeliefs()
    HarTransitions.next(HarMode.Peaceful, 1, 0.5, 1, true, beliefs) shouldBe HarMode.Violent
    HarTransitions.next(HarMode.Peaceful, 0.5, 0.5, 1, true, beliefs) shouldBe HarMode.Retreat
    HarTransitions.next(HarMode.Peaceful, 1, 0.5, 0, true, beliefs) shouldBe HarMode.Retreat
    HarTransitions.next(HarMode.Peaceful, 1, 0.5, 0, false, beliefs) shouldBe HarMode.Peaceful
  }

  it should "apply fear before de-escalation, retaining the half-threshold hysteresis and retreat memory" in {
    val witnessed = HarBeliefs(arrestOtherAround = true)
    HarTransitions.next(HarMode.Violent, 0, 1, 1, true, witnessed) shouldBe HarMode.Retreat
    HarTransitions.next(HarMode.Violent, 0, 1, 1, true, witnessed.copy(triedRetreat = true)) shouldBe HarMode.Peaceful
    HarTransitions.next(HarMode.Violent, 0.5, 1, 1, false, witnessed) shouldBe HarMode.Violent
    HarTransitions.next(HarMode.Violent, 0.499, 1, 1, false, witnessed) shouldBe HarMode.Peaceful
    HarTransitions.next(HarMode.Violent, -1, 1, 1, false, HarBeliefs()) shouldBe HarMode.Violent
  }

  it should "distinguish E<0 from E=0 and prioritize being surrounded even without confirmed fear" in {
    HarTransitions.next(HarMode.Retreat, 0, 1, 0, true, HarBeliefs()) shouldBe HarMode.Retreat
    HarTransitions.next(HarMode.Retreat, 0, 1, -0.01, true, HarBeliefs()) shouldBe HarMode.Violent
    HarTransitions.next(HarMode.Retreat, 0, 1, 1, false, HarBeliefs(surrounded = true)) shouldBe HarMode.Violent
    HarTransitions.next(HarMode.Retreat, 0, 1, 1, false, HarBeliefs()) shouldBe HarMode.Peaceful
  }

  it should "keep the attitude factor in the specified range without reducing the threshold for positive liking" in {
    HarTransitions.likingFactor(-1) shouldBe 0.5
    HarTransitions.likingFactor(-0.2) shouldBe 0.9
    HarTransitions.likingFactor(0) shouldBe 1.0
    HarTransitions.likingFactor(1) shouldBe 1.0
  }

  "HAR attitudes" should "integrate per-officer emotion counts and average all previously met officers" in {
    val c = config.copy(initialLiking = 0.2, likingRate = 0.1)
    val first = step(initial(c), HarFrame(0, 0, Vector(event(HarEventKind.FeelingArrested)), Vector(officer, other)))
    first.policeLiking.find(_.officer == officer).get.value shouldBe (0.12 +- 1e-12)
    first.evaluation.get.policeLiking shouldBe (0.16 +- 1e-12)
    val next = step(first, HarFrame(1, 0, metPolice = Vector(other),
      perceivedEmotions = Vector(HarEmotionSignal("positive", HarEmotionKind.Hope, Some(other)))))
    next.policeLiking.size shouldBe 2
    next.policeLiking.find(_.officer == other).get.value shouldBe (0.24 +- 1e-12)
    next.evaluation.get.policeLiking shouldBe (0.18 +- 1e-12)
    next.emotions.map(_.kind) shouldBe Vector(HarEmotionKind.Hope)
    next.mode shouldBe HarMode.Peaceful
  }

  it should "keep unattributed events separate from personal hostility and forget emotions whose causes ended" in {
    val first = step(initial(), HarFrame(0, 0, Vector(HarPoliceEvent("collective", HarEventKind.BeingArrested))))
    first.mode shouldBe HarMode.Retreat
    first.policeLiking shouldBe empty
    val next = step(first, HarFrame(1, 0))
    next.mode shouldBe HarMode.Peaceful
    next.emotions shouldBe empty
    next.beliefs.surrounded shouldBe false
  }

  it should "convert perceived confirmed fear for violent observers while preserving directly confirmed arrest fear" in {
    val violent = initial().copy(mode = HarMode.Violent)
    val perceived = step(violent, HarFrame(0, 0, metPolice = Vector(officer),
      perceivedEmotions = Vector(HarEmotionSignal("neighbor", HarEmotionKind.FearConfirmed, Some(officer)))))
    perceived.mode shouldBe HarMode.Violent
    perceived.emotions.head.kind shouldBe HarEmotionKind.Fear
    val direct = step(violent, HarFrame(0, 0, Vector(event(HarEventKind.BeingArrested)), Vector(officer)))
    direct.mode shouldBe HarMode.Retreat
    direct.emotions.head.kind shouldBe HarEmotionKind.FearConfirmed
  }

  "HAR energy" should "consume confirmed running without recharging or clamping negative energy and prohibit exhausted attacks" in {
    val first = step(initial(config.copy(initialEnergy = 0.5)), HarFrame(0, 0,
      Vector(event(HarEventKind.BeingArrested)), Vector(officer)))
    val next = step(first, HarFrame(1, 0, Vector(event(HarEventKind.BeingArrested)), Vector(officer),
      completedAction = HarCompletedAction(HarActionKind.Retreat, 1)))
    next.energy shouldBe -0.5
    next.mode shouldBe HarMode.Violent
    next.beliefs.triedRetreat shouldBe true
    next.evaluation.get.intention shouldBe HarIntention.Hold
    HarCore.step(next, HarFrame(2, 0, completedAction = HarCompletedAction(HarActionKind.Attack, 1))) shouldBe Left(HarStepRejection.InvalidAction)
    step(next, HarFrame(2, 0)).energy shouldBe -0.5
    val zero = step(initial().copy(mode = HarMode.Retreat, energy = 0), HarFrame(0, 0,
      Vector(event(HarEventKind.BeingArrested)), Vector(officer)))
    zero.mode shouldBe HarMode.Retreat
    zero.evaluation.get.intention shouldBe HarIntention.Hold
  }

  "HAR replay" should "restore all mental state and apply an identical cycle once regardless of input order" in {
    val frame = HarFrame(0, 0, Vector(event(HarEventKind.SpatialIncursion, "a"), event(HarEventKind.Outnumbered, "b")), Vector(other, officer))
    val first = step(initial(), frame)
    val restored = JsonUtil.fromJson[HarState](JsonUtil.toJson(first))
    restored shouldBe first
    HarCore.step(restored, frame.copy(events = frame.events.reverse, metPolice = frame.metPolice.reverse)) shouldBe Right(first)
    HarCore.step(restored, frame.copy(arrestProbability = 1)) shouldBe Left(HarStepRejection.ConflictingReplay)
    HarCore.step(restored, frame.copy(tick = 2)) shouldBe Left(HarStepRejection.SkippedCycle)
    val second = step(restored, HarFrame(1, 0))
    HarCore.step(second, frame) shouldBe Left(HarStepRejection.StaleTick)
  }

  it should "reject unbounded inputs, unknown causes and unstable integration without silently clipping liking" in {
    HarCore.step(initial(), HarFrame(0, 0, Vector(event(HarEventKind.SpatialIncursion)))) shouldBe Left(HarStepRejection.UnknownCause)
    HarCore.step(initial(config.copy(maxPoliceContacts = 1)), HarFrame(0, 0, metPolice = Vector(officer, other))) shouldBe Left(HarStepRejection.BudgetExceeded)
    HarCore.step(initial(config.copy(maxSignals = 1)), HarFrame(0, 0, Vector(event(HarEventKind.BeingArrested)), Vector(officer))) shouldBe Left(HarStepRejection.BudgetExceeded)
    HarCore.step(initial(config.copy(likingRate = 1, neuroticism = Some(0))), HarFrame(0, 0,
      Vector(event(HarEventKind.BeingArrested)), Vector(officer))) shouldBe Left(HarStepRejection.UnstableLikingStep)
    HarCore.step(initial(), HarFrame(0, 0, completedAction = HarCompletedAction(HarActionKind.Attack, 1))) shouldBe Left(HarStepRejection.InvalidAction)
  }

  "HAR initialization" should "keep G, R and neuroticism fixed, separate from Lemos hardship and serialize integer JSON traits" in {
    val c = HarConfig(seed = 42)
    HarInitialization.initialize(c, 100) shouldBe HarInitialization.initialize(c, 100)
    HarInitialization.initialize(c, 100).traits should not be HarInitialization.initialize(c, 101).traits
    val parsed = JsonUtil.fromJson[HarConfig]("""{"grievance":1,"riskAversion":0,"neuroticism":1}""")
    HarInitialization.initialize(parsed, 100).traits shouldBe HarTraits(1, 0, 1)
    an[IllegalArgumentException] should be thrownBy HarConfig(neuroticism = Some(1.1))
    an[IllegalArgumentException] should be thrownBy HarConfig(initialEnergy = Double.NaN)
    an[IllegalArgumentException] should be thrownBy HarConfig(maxSignals = 0)
  }
}
