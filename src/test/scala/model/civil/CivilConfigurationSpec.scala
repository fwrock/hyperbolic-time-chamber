package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.configuration.ActorDataSource
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.civil.entity.state.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilConfigurationSpec extends AnyFlatSpec with Matchers {
  "Civil configuration" should "be disabled by default and read explicit global settings" in {
    CivilConfig.fromConfig(ConfigFactory.load()).enabled shouldBe false
    val config = CivilConfig.fromConfig(ConfigFactory.parseString("""
      htc.civil {
        enabled = true
        destination-node-id = 9223372036854770000
        evaluation-interval-ticks = 17
        resume-policy = "NextActivity"
      }
    """).withFallback(ConfigFactory.load()))
    config.destinationNodeId shouldBe Some(9223372036854770000L)
    config.evaluationIntervalTicks shouldBe 17L
    config.resumePolicy shouldBe CivilResumePolicy.NextActivity
  }

  it should "reject missing destinations and invalid timing" in {
    an[IllegalArgumentException] should be thrownBy CivilConfig(enabled = true)
    an[IllegalArgumentException] should be thrownBy CivilConfig(evaluationIntervalTicks = 0L)
    an[IllegalArgumentException] should be thrownBy CivilConfig(evaluationEndTick = 0L)
    an[IllegalArgumentException] should be thrownBy CivilConfig(participationDurationTicks = -1L)
    an[IllegalArgumentException] should be thrownBy CivilConfig(enabled = true,
      destinationNodeId = Some(1L), participationTick = 86400L)
  }

  it should "load Epstein environment selection, fixed traits and risk variant from global configuration" in {
    val config = CivilConfig.fromConfig(ConfigFactory.parseString("""
      htc.civil {
        enabled = true
        behavior = "Epstein"
        destination-node-id = 1
        environment-id = 500
        environment-creation-type = "PoolDistributed"
        epstein {
          hardship = 0.8
          risk-aversion = 0.2
          risk-formula = "NetLogoFloor"
          seed = 42
        }
      }
    """).withFallback(ConfigFactory.load()))
    config.behavior shouldBe CivilBehaviorKind.Epstein
    config.environment shouldBe Some(CivilEnvironmentRef(500L, CreationTypeEnum.PoolDistributed))
    config.epstein.seed shouldBe 42L
    config.epstein.riskFormula.toString shouldBe "NetLogoFloor"
    val state = CivilState(config).initialized(1L)
    state.epsteinTraits.get.hardship shouldBe 0.8
    state.epsteinTraits.get.riskAversion shouldBe 0.2
  }

  it should "reject unknown behavior and resume policies" in {
    for (setting <- List("behavior = Unknown", "resume-policy = Teleport")) {
      an[IllegalArgumentException] should be thrownBy CivilConfig.fromConfig(
        ConfigFactory.parseString(s"htc.civil { $setting }").withFallback(ConfigFactory.load()))
    }
  }

  it should "reject next-activity resumption with fixed private vehicles while preserving the default policy" in {
    val config = CivilConfig(enabled = true, destinationNodeId = Some(2L))
    noException should be thrownBy config.validatePlan(hasFixedPrivateVehicleLeg = true)
    noException should be thrownBy config.copy(resumePolicy = CivilResumePolicy.NextActivity)
      .validatePlan(hasFixedPrivateVehicleLeg = false)
    an[IllegalArgumentException] should be thrownBy config.copy(resumePolicy = CivilResumePolicy.NextActivity)
      .validatePlan(hasFixedPrivateVehicleLeg = true)
    noException should be thrownBy config.copy(enabled = false, resumePolicy = CivilResumePolicy.NextActivity)
      .validatePlan(hasFixedPrivateVehicleLeg = true)
  }

  it should "round-trip configuration and social progress with 64-bit node identifiers" in {
    val state = CivilState(CivilConfig(enabled = true, destinationNodeId = Some(9223372036854770000L)),
      CivilStatus.Active, ParticipationPhase.Present, Some(100L), Some(200L), Some(200L))
    JsonUtil.fromJson[CivilState](JsonUtil.toJson(state)) shouldBe state
  }

  it should "load independent adhesion and an absolute event end without changing legacy defaults" in {
    CivilConfig.fromConfig(ConfigFactory.load()).adhesion shouldBe None
    CivilConfig.fromConfig(ConfigFactory.load()).eventEndTick shouldBe None
    val config = CivilConfig.fromConfig(ConfigFactory.parseString("""
      htc.civil {
        enabled = true
        destination-node-id = 2
        event-end-tick = 700
        adhesion { kind = Probability, probability-per-evaluation = 0.25, seed = 41 }
      }
    """))
    config.eventEndTick shouldBe Some(700L)
    config.adhesion shouldBe Some(CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(0.25), 41))
    val a = CivilState(config).initialized(9223372036854770000L)
    a.adhesionSeed should not be CivilState(config).initialized(9223372036854770001L).adhesionSeed
    a.initialized(9223372036854770000L) shouldBe a
    JsonUtil.fromJson[CivilState](JsonUtil.toJson(a)) shouldBe a
  }

  it should "reject ambiguous policies, missing probabilities and invalid absolute timing" in {
    an[IllegalArgumentException] should be thrownBy CivilAdhesionConfig(CivilAdhesionKind.Probability)
    for (p <- List(-0.1, 1.1, Double.NaN, Double.PositiveInfinity)) {
      an[IllegalArgumentException] should be thrownBy CivilAdhesionConfig(CivilAdhesionKind.Probability, Some(p))
    }
    an[IllegalArgumentException] should be thrownBy CivilAdhesionConfig(CivilAdhesionKind.Scheduled, Some(0.5))
    an[IllegalArgumentException] should be thrownBy CivilConfig(plannedParticipation = true,
      adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Scheduled)))
    an[IllegalArgumentException] should be thrownBy CivilConfig(adhesion = Some(CivilAdhesionConfig(CivilAdhesionKind.Model)))
    an[IllegalArgumentException] should be thrownBy CivilConfig(eventEndTick = Some(0))
  }

  "Civil actor selection" should "resolve one stable class label to the active model" in {
    val active = ModelBindings.active
    StringUtil.getModelClassName("civil.actor.Civilian") shouldBe
      s"org.interscity.htc.model.civil.coupling.mobility.${active.namespace}.Civilian"
    for (namespace <- List("hybrid", "mobility")) {
      val target = ModelBindings.forNamespace(namespace).actorClassAliases("civil.actor.Civilian")
      val parent = Class.forName(s"org.interscity.htc.model.$namespace.actor.Person")
      parent.isAssignableFrom(Class.forName(s"org.interscity.htc.model.$target")) shouldBe true
      noException should be thrownBy ModelBindings.requireScenarioMatches(namespace, List("civil.actor.Civilian", target))
      an[IllegalArgumentException] should be thrownBy ModelBindings.requireScenarioMatches(
        if (namespace == "hybrid") "mobility" else "hybrid", List(target))
    }
  }

  it should "include both civilian specializations in person preflight validation" in {
    def source(name: String) = ActorDataSource("civilians", name, CreationTypeEnum.PoolDistributed, null)
    org.interscity.htc.core.actor.manager.load.ScenarioPreflightValidator.isPersonSource(
      source("civil.coupling.mobility.hybrid.Civilian")) shouldBe true
    org.interscity.htc.model.mobility.decision.MobilityScenarioPreflight.isPersonSource(
      source("civil.coupling.mobility.mobility.Civilian")) shouldBe true
    org.interscity.htc.core.actor.manager.load.ScenarioPreflightValidator.isPersonSource(
      source("civil.coupling.mobility.mobility.Civilian")) shouldBe false
  }
}
