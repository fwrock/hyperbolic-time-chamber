package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.epstein.*
import org.interscity.htc.model.civil.entity.state.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class EpsteinBehaviorSpec extends AnyFlatSpec with Matchers {
  private def observation(active: Int = 0, police: Int = 0, legitimacy: Double = 0.0) =
    CivilNeighborhoodObservation(0L, 1L, active, police, legitimacy)

  "Epstein's decision rule" should "use prospective self-inclusion and the original continuous arrest probability" in {
    val assessed = EpsteinBehavior.assess(EpsteinConfig(), EpsteinTraits(0.9, 1.0), observation(police = 1))
    assessed.grievance shouldBe 0.9
    assessed.arrestProbability shouldBe 0.9 +- 1e-12
    assessed.netRisk shouldBe 0.9 +- 1e-12
    assessed.active shouldBe false
  }

  it should "activate without police and reduce deterrence as other active neighbors increase" in {
    val config = EpsteinConfig()
    val traits = EpsteinTraits(0.9, 1.0)
    EpsteinBehavior.assess(config, traits, observation()).active shouldBe true
    val surrounded = EpsteinBehavior.assess(config, traits, observation(police = 1))
    val supported = EpsteinBehavior.assess(config, traits, observation(active = 9, police = 1))
    supported.arrestProbability should be < surrounded.arrestProbability
    supported.active shouldBe true
  }

  it should "use a strict threshold and preserve the meaning of legitimacy and risk aversion" in {
    EpsteinBehavior.assess(EpsteinConfig(), EpsteinTraits(0.1, 0), observation()).active shouldBe false
    EpsteinBehavior.assess(EpsteinConfig(), EpsteinTraits(1.0, 0), observation(legitimacy = 1)).active shouldBe false
    EpsteinBehavior.assess(EpsteinConfig(), EpsteinTraits(1.0, 0), observation(police = 100)).active shouldBe true
  }

  it should "expose NetLogo's floor adaptation separately from the original formulation" in {
    val config = EpsteinConfig()
    val traits = EpsteinTraits(0.5, 1.0)
    val continuous = EpsteinBehavior.assess(config, traits, observation(active = 2, police = 1))
    val floored = EpsteinBehavior.assess(config.copy(riskFormula = EpsteinRiskFormula.NetLogoFloor), traits,
      observation(active = 2, police = 1))
    continuous.arrestProbability should be > 0.0
    floored.arrestProbability shouldBe 0.0
    continuous.active shouldBe false
    floored.active shouldBe true
  }

  "Individual traits" should "be stable across repeated initialization and independent of population evaluation order" in {
    val config = EpsteinConfig(seed = 42L)
    val forward = (1L to 100L).map(id => id -> EpsteinConfig.traits(config, id)).toMap
    val reverse = (1L to 100L).reverse.map(id => id -> EpsteinConfig.traits(config, id)).toMap
    forward shouldBe reverse
    forward.values.forall(t => t.hardship >= 0 && t.hardship < 1 && t.riskAversion >= 0 && t.riskAversion < 1) shouldBe true
    forward.values.toSet.size shouldBe 100
    forward(1L) should not be EpsteinConfig.traits(config.copy(seed = 43L), 1L)
    EpsteinConfig.traits(config.copy(hardship = Some(0.8), riskAversion = Some(0.2)), 1L) shouldBe EpsteinTraits(0.8, 0.2)
  }

  it should "survive state serialization and avoid resampling restored traits" in {
    val config = CivilConfig(enabled = true, behavior = CivilBehaviorKind.Epstein,
      destinationNodeId = Some(1L), environment = Some(CivilEnvironmentRef(500L)))
    val state = CivilState(config).initialized(7L)
    val restored = JsonUtil.fromJson[CivilState](JsonUtil.toJson(state))
    restored shouldBe state
    restored.initialized(99L).epsteinTraits shouldBe state.epsteinTraits
  }

  it should "reject invalid traits, parameters, observations and missing environment configuration" in {
    an[IllegalArgumentException] should be thrownBy EpsteinConfig(hardship = Some(Double.NaN))
    an[IllegalArgumentException] should be thrownBy EpsteinConfig(riskAversion = Some(1.1))
    an[IllegalArgumentException] should be thrownBy EpsteinConfig(arrestScale = 0)
    an[IllegalArgumentException] should be thrownBy observation(active = -1)
    an[IllegalArgumentException] should be thrownBy observation(legitimacy = 1.1)
    an[IllegalArgumentException] should be thrownBy CivilConfig(enabled = true,
      behavior = CivilBehaviorKind.Epstein, destinationNodeId = Some(1L))
  }
}
