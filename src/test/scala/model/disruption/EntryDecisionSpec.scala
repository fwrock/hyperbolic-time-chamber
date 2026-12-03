package org.interscity.htc.model.disruption

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class EntryDecisionSpec extends AnyFlatSpec with Matchers {
  private def request(clearance: Option[Long] = None) = {
    val observation = DisruptionObservation(10, 0, true, 0.5, List("flood"), clearance)
    val offer = LinkEntryOffer(7, 1, 2, observation, 20, 40, EntryOfferToken(501, 10, List("flood"), 0.5, 40))
    EntryRouteRequest(offer, 3, List(RoadHop(10, 2), RoadHop(11, 3)), Nil, 10, 1)
  }
  private def options(detour: Option[Double] = Some(30)) = EntryRouteOptions(
    Some(EntryRouteEstimate(request().remainingRoute, 50)),
    detour.map(t => EntryRouteEstimate(List(RoadHop(12, 3)), t)), Some(30))
  private def choose(policy: DisruptionPolicy, req: EntryRouteRequest = request(),
    opts: EntryRouteOptions = options(), now: Long = 0, memory: EntryDecisionMemory = EntryDecisionMemory()) =
    EntryDecisionRule.choose(policy, req, opts, now, memory)

  "Entry decisions" should "accept a slowdown within the person's tolerance without rerouting" in {
    choose(DisruptionPolicy(acceptableDelayTicks = 20))._1.action shouldBe EntryAction.Enter
  }
  it should "choose a sufficiently better detour and remember the route-change tick" in {
    val (decision, memory) = choose(DisruptionPolicy(acceptableDelayTicks = 0, minimumRerouteBenefitTicks = 15))
    decision.action shouldBe EntryAction.Reroute
    decision.route shouldBe List(RoadHop(12, 3))
    memory.lastRerouteTick shouldBe Some(0L)
  }
  it should "reject small improvements and equal-cost route changes" in {
    val policy = DisruptionPolicy(acceptableDelayTicks = 0, maximumWaitTicks = 0, minimumRerouteBenefitTicks = 15)
    choose(policy, opts = options(Some(40)))._1.action shouldBe EntryAction.Enter
    choose(policy.copy(minimumRerouteBenefitTicks = 0), opts = options(Some(50)))._1.action shouldBe EntryAction.Enter
  }
  it should "respect the cooldown even when a new detour looks attractive" in {
    val policy = DisruptionPolicy(acceptableDelayTicks = 0, maximumWaitTicks = 0, rerouteCooldownTicks = 60)
    choose(policy, now = 10, memory = EntryDecisionMemory(lastRerouteTick = Some(0)))._1.action shouldBe EntryAction.Enter
    choose(policy, now = 60, memory = EntryDecisionMemory(lastRerouteTick = Some(0)))._1.action shouldBe EntryAction.Reroute
  }
  it should "compare announced waiting plus travel against both other options" in {
    val policy = DisruptionPolicy(acceptableDelayTicks = 0, minimumRerouteBenefitTicks = 0)
    val (decision, _) = choose(policy, request(Some(5)), options(Some(40)))
    decision shouldBe EntryDecision(EntryAction.Wait, EntryDecisionReason.AnnouncedClearance, Some(5))
    choose(policy, request(Some(5)), options(Some(32)))._1.action shouldBe EntryAction.Reroute
  }
  it should "bound unknown-clearance waits across repeated offers and eventually enter a passable road" in {
    val policy = DisruptionPolicy(acceptableDelayTicks = 0, reconsiderAfterTicks = 10, maximumWaitTicks = 20)
    val (first, m1) = choose(policy, opts = options(None))
    first.reconsiderTick shouldBe Some(10L)
    val (second, m2) = choose(policy, opts = options(None), now = 10, memory = m1)
    second.reconsiderTick shouldBe Some(20L)
    val (third, m3) = choose(policy, opts = options(None), now = 20, memory = m2)
    third shouldBe EntryDecision(EntryAction.Enter, EntryDecisionReason.WaitBudgetExhausted)
    m3.waitSinceTick shouldBe None
  }
  it should "never invent a clearance time or wait past the configured budget" in {
    val policy = DisruptionPolicy(acceptableDelayTicks = 0, maximumWaitTicks = 3)
    choose(policy, opts = options(None))._1.reconsiderTick shouldBe Some(3L)
    choose(policy, request(Some(10)), options(None))._1.action shouldBe EntryAction.Enter
  }
  it should "wait for a feasible journey rather than enter a route with a known closed suffix" in {
    val unavailable = EntryRouteOptions(None, None, None)
    choose(DisruptionPolicy(maximumWaitTicks = 0), opts = unavailable)._1.reason shouldBe EntryDecisionReason.NoFeasibleRoute
  }
  it should "honor explicit continue and plan-change policies" in {
    choose(DisruptionPolicy(response = JourneyResponse.Continue))._1.action shouldBe EntryAction.Enter
    choose(DisruptionPolicy(response = JourneyResponse.ReturnToOrigin))._1.action shouldBe EntryAction.ChangePlan
    choose(DisruptionPolicy(response = JourneyResponse.SkipActivity))._1.action shouldBe EntryAction.ChangePlan
  }
  it should "reject negative policy thresholds" in {
    intercept[IllegalArgumentException](DisruptionPolicy(acceptableDelayTicks = -1))
    intercept[IllegalArgumentException](DisruptionPolicy(maximumWaitTicks = -1))
    intercept[IllegalArgumentException](DisruptionPolicy(minimumRerouteBenefitTicks = -1))
    intercept[IllegalArgumentException](DisruptionPolicy(rerouteCooldownTicks = -1))
  }
  it should "apply a plan change only once when the replacement journey encounters the same offer" in {
    for (response <- List(JourneyResponse.SkipActivity, JourneyResponse.ReturnToOrigin)) {
      val policy = DisruptionPolicy(response = response)
      val (first, memory) = choose(policy)
      first.action shouldBe EntryAction.ChangePlan
      choose(policy, memory = memory)._1.action shouldBe EntryAction.Enter
      val (_, changed) = choose(policy.copy(acceptableDelayTicks = 0), memory = memory)
      changed.appliedPlanChanges shouldBe memory.appliedPlanChanges
    }
  }

  "Entry travel estimates" should "convert road lengths to clock ticks and preserve the Link's offered estimate" in {
    var excluded = Set.empty[Long]
    val estimator = new EntryRouteEstimator(Map(10L -> 200.0, 11L -> 100.0, 12L -> 300.0).get,
      (_, _, ignored, _) => { excluded = ignored; Some(List(RoadHop(12, 3))) })
    val result = estimator.estimate(request())
    result.current.get.travelTicks shouldBe 50.0
    result.nominalCurrentTicks shouldBe Some(30.0)
    result.detour.get.travelTicks shouldBe 30.0
    excluded should contain (10L)
    estimator.estimate(request().copy(secondsPerTick = 0.5)).detour.get.travelTicks shouldBe 60.0
  }
  it should "use only supplied knowledge and reject a current route whose suffix is known closed" in {
    val estimator = new EntryRouteEstimator(Map(11L -> 100.0, 12L -> 300.0).get,
      (_, _, _, _) => Some(List(RoadHop(12, 3))))
    val closed = DisruptionObservation(11, 0, false, 0, List("block"))
    val result = estimator.estimate(request().copy(knownConditions = List(closed)))
    result.current shouldBe None
    result.detour.get.travelTicks shouldBe 30.0
  }
  "MICRO consent" should "accept a cheaper reachable lane while preserving actor, incident and cost bounds" in {
    val token=EntryOfferToken(501,10,List("zone"),.5,40,microSnapshot=true)
    val observation=DisruptionObservation(10,2,true,.8,List("zone"))
    token.matches(501,observation,30) shouldBe true
    token.matches(501,observation,41) shouldBe false
    token.matches(502,observation,30) shouldBe false
    token.matches(501,observation.copy(activeIds=List("new")),30) shouldBe false
    token.matches(501,observation.copy(entryAllowed=false),30) shouldBe false
    token.copy(microSnapshot=false).matches(501,observation,30) shouldBe false
  }

}
