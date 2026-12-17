package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.*
import org.interscity.htc.model.civil.behavior.epstein.*
import org.interscity.htc.model.civil.behavior.lemos.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{CivilNeighborhood, LemosPopulation}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LemosBehaviorSpec extends AnyFlatSpec with Matchers {
  "Lemos legitimacy" should "implement the four original functions with exclusive q/a/f/j counts" in {
    val counts = LemosCounts(6, 2, 1, 1)
    counts.total shouldBe 10L
    LemosLegitimacy.compute(0.85, counts, LemosLegitimacyFunction.WeightedAverage) shouldBe (0.51 +- 1e-12)
    LemosLegitimacy.compute(0.85, counts, LemosLegitimacyFunction.GeometricMean) shouldBe (0.51 +- 1e-12)
    LemosLegitimacy.compute(0.85, counts, LemosLegitimacyFunction.SystemSupport) shouldBe (0.425 +- 1e-12)
    LemosLegitimacy.compute(0.85, counts, LemosLegitimacyFunction.Justification) shouldBe (0.51 +- 1e-12)
    val mixed = LemosCounts(5, 2, 1, 2)
    val support = 1 - 1 / math.sqrt(2)
    val just = 0.35 + 0.5 * support
    LemosLegitimacy.compute(0.85, mixed, LemosLegitimacyFunction.WeightedAverage) shouldBe (0.85 * (0.25 + 0.5 * just) +- 1e-12)
    LemosLegitimacy.compute(0.85, mixed, LemosLegitimacyFunction.GeometricMean) shouldBe (0.85 * math.cbrt(0.25 * just) +- 1e-12)
  }

  it should "keep the floor discontinuity, the all-quiet initial feedback and empty-population fallback" in {
    LemosLegitimacy.compute(1, LemosCounts(1, 1), LemosLegitimacyFunction.SystemSupport) shouldBe (1 - 1 / math.sqrt(2) +- 1e-12)
    LemosLegitimacy.compute(1, LemosCounts(1, 2), LemosLegitimacyFunction.SystemSupport) shouldBe (1 - 1 / math.sqrt(2) +- 1e-12)
    LemosLegitimacy.compute(1, LemosCounts(2, 1), LemosLegitimacyFunction.SystemSupport) shouldBe (1 - 1 / math.sqrt(2) +- 1e-12)
    LemosLegitimacy.compute(1, LemosCounts(3, 1), LemosLegitimacyFunction.SystemSupport) shouldBe (0.5 +- 1e-12)
    LemosLegitimacy.compute(1, LemosCounts(10), LemosLegitimacyFunction.WeightedAverage) shouldBe 0.9921875
    for (fn <- LemosLegitimacyFunction.values) {
      LemosLegitimacy.compute(0.85, LemosCounts(), fn) shouldBe 0.85
      LemosLegitimacy.compute(0.85, LemosCounts(active = 10), fn) shouldBe 0.0
    }
    LemosLegitimacy.compute(1, LemosCounts(jailed = 10), LemosLegitimacyFunction.Justification) shouldBe 0.5
  }

  "Lemos activation" should "keep its floor arrest probability and prospective self-inclusion separate from continuous Epstein" in {
    val config = LemosConfig(mode = LemosLegitimacyMode.None)
    val observation = CivilNeighborhoodObservation(10, 1, 3, 3, 0,
      Some(LemosObservation(LemosCounts(active = 3), LemosCounts(active = 4))))
    val noRisk = LemosBehavior.assess(config, EpsteinTraits(1, 1), observation, CivilStatus.Inactive)
    noRisk.legitimacy shouldBe 0.85
    noRisk.arrestProbability shouldBe 0
    noRisk.active shouldBe true
    val risk = LemosBehavior.assess(config, EpsteinTraits(1, 1), observation.copy(police = 4), CivilStatus.Inactive)
    risk.arrestProbability shouldBe (0.9 +- 1e-12)
    risk.active shouldBe false
    val mixedProfiles = observation.copy(otherActiveCitizens = 999, police = 1,
      lemos = Some(LemosObservation(LemosCounts(quiet = 2), LemosCounts(quiet = 2))))
    LemosBehavior.assess(config, EpsteinTraits(1, 1), mixedProfiles, CivilStatus.Inactive).arrestProbability shouldBe (0.9 +- 1e-12)
    EpsteinBehavior.assess(EpsteinConfig(), EpsteinTraits(1, 1), observation.copy(legitimacy = 0.85)).arrestProbability should be > 0.0
  }

  it should "distinguish fixed, global and locally perceived populations and retain the last valid global value" in {
    val observation = CivilNeighborhoodObservation(10, 1, 0, 0, 1,
      Some(LemosObservation(LemosCounts(), LemosCounts(active = 10))))
    val config = LemosConfig()
    val global = LemosBehavior.assess(config, EpsteinTraits(1, 0), observation, CivilStatus.Inactive)
    global.legitimacy shouldBe 0
    val local = LemosBehavior.assess(config.copy(mode = LemosLegitimacyMode.Agents), EpsteinTraits(1, 0), observation, CivilStatus.Inactive)
    local.counts shouldBe LemosCounts(quiet = 1)
    local.legitimacy should be > 0.0
    val fallback = observation.copy(lemos = Some(LemosObservation(LemosCounts(), LemosCounts(), Some(LemosCounts(6, 2, 1, 1)))))
    LemosBehavior.assess(config, EpsteinTraits(1, 0), fallback, CivilStatus.Inactive).legitimacy shouldBe (0.51 +- 1e-12)
  }

  it should "persist stable Lemos traits and reuse the exact assessment after updating social status" in {
    val config = CivilConfig(enabled = true, behavior = CivilBehaviorKind.Lemos2015, destinationNodeId = Some(1),
      environment = Some(CivilEnvironmentRef(500)), lemos = LemosConfig(mode = LemosLegitimacyMode.Agents))
    val initial = CivilState(config).initialized(100)
    initial.initialized(100).lemosTraits shouldBe initial.lemosTraits
    JsonUtil.fromJson[CivilState](JsonUtil.toJson(initial)).lemosTraits shouldBe initial.lemosTraits
    val observation = CivilNeighborhoodObservation(10, 1, 0, 0, 1, Some(LemosObservation(LemosCounts(), LemosCounts())))
    val assessment = LemosBehavior.assess(config.lemos, EpsteinTraits(0, 0), observation, CivilStatus.Inactive)
    val state = initial.copy(status = CivilStatus.Active, lastLemosEvaluation = Some(assessment))
    LemosBehavior.evaluate(state, CivilObservation(10, 1, Some(observation))) shouldBe CivilDecision.Withdraw
  }

  "Lemos population" should "exclude other profiles, preserve global prisoners and use only visible local identities" in {
    val kinds = List(CivilStatus.Inactive, CivilStatus.Active, CivilStatus.Fighting, CivilStatus.Detained)
    val members = kinds.zipWithIndex.map { case (status, i) => s"civil:$i" -> List(CivilPresence(-1, 1, status,
      behavior = CivilBehaviorKind.Lemos2015)) }.toMap + ("epstein" -> List(CivilPresence(-1, 1, CivilStatus.Active)))
    val state = CivilEnvironmentState(members = members)
    val global = LemosPopulation.snapshot(state, 10)
    global.counts shouldBe LemosCounts(1, 1, 1, 1)
    val local = LemosPopulation.observe(state, "civil:0", 1, 10, Some(Vector(CivilEntityRef(1, "civil"))), global)
    local.localOthers shouldBe LemosCounts(active = 1)
    val changed = CivilNeighborhood.updated(state, "civil:1", CivilPresence(10, 1, CivilStatus.Detained, behavior = CivilBehaviorKind.Lemos2015))
    LemosPopulation.snapshot(changed, 10).counts shouldBe global.counts
    LemosPopulation.snapshot(changed, 11).counts shouldBe LemosCounts(1, 0, 1, 2)
    val empty = changed.copy(members = Map.empty, lemosGlobalSnapshot = Some(global))
    LemosPopulation.snapshot(empty, 11).lastNonempty shouldBe Some(global.counts)
  }

  it should "reject invalid configuration and conserve population through all statuses" in {
    an[IllegalArgumentException] should be thrownBy LemosCounts(quiet = -1)
    an[ArithmeticException] should be thrownBy LemosCounts(Long.MaxValue, 1)
    an[IllegalArgumentException] should be thrownBy LemosConfig(initialLegitimacy = Double.NaN)
    CivilStatus.values.foldLeft(LemosCounts())(_.add(_)) shouldBe LemosCounts(1, 1, 1, 1)
    val json = """{"individual":{"hardship":1,"riskAversion":0}}"""
    val parsed = JsonUtil.fromJson[LemosConfig](json)
    parsed.individual.hardship shouldBe Some(1.0)
    parsed.individual.riskAversion shouldBe Some(0.0)
  }
}
