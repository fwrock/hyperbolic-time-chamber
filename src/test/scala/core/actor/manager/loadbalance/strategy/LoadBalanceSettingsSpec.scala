package org.interscity.htc
package core.actor.manager.loadbalance.strategy

import com.typesafe.config.ConfigFactory
import core.enumeration.LoadBalanceStrategyEnum
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LoadBalanceSettingsSpec extends AnyFlatSpec with Matchers {
  private def settings(overrides: String = "") = LoadBalanceSettings.read(
    ConfigFactory.parseString(overrides).withFallback(ConfigFactory.load()))

  "load balancing startup settings" should "accept the shipped configuration and explicit supported strategies" in {
    settings().strategyConfig.initialSpatialDepth shouldBe 2
    for ((name, kind) <- Seq("hybrid" -> LoadBalanceStrategyEnum.Hybrid,
      "geo-affinity" -> LoadBalanceStrategyEnum.GeoAffinity, "type-aware" -> LoadBalanceStrategyEnum.TypeAware,
      "default" -> LoadBalanceStrategyEnum.Default, "disabled" -> LoadBalanceStrategyEnum.Disabled))
      settings(s"htc.load-balance-manager.strategy=$name").strategyType shouldBe kind
  }

  it should "reject invalid strategy parameters instead of silently replacing them" in {
    for (value <- Seq("strategy=unknown", "quadtree.initial-depth=99", "quadtree.max-actors-per-shard=0",
      "migration.max-concurrent=0", "geo-affinity.weight=1.5", "metrics.interval-seconds=0"))
      intercept[IllegalArgumentException](settings(s"htc.load-balance-manager.$value"))
  }

  it should "reject unusable geographic extents before regions are created" in {
    intercept[IllegalArgumentException](settings("""
      htc.load-balance-manager.world-bounds { min-x=10, max-x=5, min-y=0, max-y=1 }
    """))
  }

  it should "accept directed degree weights and reject negative factors" in {
    val overrides = """
      htc.load-balance-manager.strategy = conk
      htc.load-balance-manager.conk.weighting = degree
      htc.load-balance-manager.conk.degree.incoming-factor = 2.0
    """
    settings(overrides).strategyType shouldBe LoadBalanceStrategyEnum.Conk
    intercept[IllegalArgumentException](
      settings(overrides + "\nhtc.load-balance-manager.conk.degree.outgoing-factor = -1.0"))
  }

  it should "require valid settings for every signal in combined weights" in {
    val overrides = """
      htc.load-balance-manager.strategy = conk
      htc.load-balance-manager.conk.weighting = combined
    """
    intercept[IllegalArgumentException](settings(overrides))
    val withScores = overrides + "\nhtc.load-balance-manager.conk.betweenness.score-file = scores.json"
    settings(withScores).strategyType shouldBe LoadBalanceStrategyEnum.Conk
    for (invalid <- Seq("degree.incoming-factor = -1", "corridor.radius-meters = 0",
      "local-demand.window-ticks = 0", "betweenness.link-factor = -1"))
      intercept[IllegalArgumentException](settings(withScores + s"\nhtc.load-balance-manager.conk.$invalid"))
  }
}
