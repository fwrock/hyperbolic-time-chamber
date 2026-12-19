package org.interscity.htc
package core.actor.manager.loadbalance.strategy

import com.typesafe.config.Config
import core.entity.control.loadbalance.SpatialBounds
import core.enumeration.LoadBalanceStrategyEnum
import core.modelbinding.CorridorParameters

case class LoadBalanceSettings(strategyName: String, strategyType: LoadBalanceStrategyEnum,
  worldBounds: SpatialBounds, strategyConfig: StrategyConfig)

object LoadBalanceSettings {
  private val prefix = "htc.load-balance-manager."

  def conkEnabled(config: Config): Boolean =
    config.getBoolean(prefix + "enabled") && config.getString(prefix + "strategy").equalsIgnoreCase("conk")

  def liveBalancingEnabled(config: Config): Boolean =
    config.getBoolean(prefix + "enabled") && !conkEnabled(config)

  def conkParameters(config: Config): (Int, Double) = {
    val depth = config.getInt(prefix + "conk.max-depth")
    val tolerance = config.getDouble(prefix + "conk.tolerance")
    require(depth >= 0 && depth <= 31, "CONK depth must be between 0 and 31")
    require(tolerance.isFinite && tolerance >= 0.0, "CONK tolerance must be finite and nonnegative")
    depth -> tolerance
  }

  def conkWeighting(config: Config): String = {
    val weighting = config.getString(prefix + "conk.weighting")
    weighting match {
      case "unit" => ()
      case "local-demand" => conkDemandParameters(config)
      case "corridor" =>
        conkDemandParameters(config)
        conkCorridorParameters(config)
      case "degree" => conkDegreeParameters(config)
      case "betweenness" => conkBetweennessParameters(config)
      case "combined" =>
        conkDemandParameters(config)
        conkCorridorParameters(config)
        conkDegreeParameters(config)
        conkBetweennessParameters(config)
      case _ => throw new IllegalArgumentException(s"unknown CONK weighting '$weighting'")
    }
    weighting
  }

  def conkDegreeParameters(config: Config): (Double, Double) = {
    val incoming = config.getDouble(prefix + "conk.degree.incoming-factor")
    val outgoing = config.getDouble(prefix + "conk.degree.outgoing-factor")
    require(incoming.isFinite && outgoing.isFinite && incoming >= 0.0 && outgoing >= 0.0,
      "CONK degree factors must be finite and nonnegative")
    incoming -> outgoing
  }

  def conkCorridorParameters(config: Config): CorridorParameters =
    CorridorParameters(config.getDouble(prefix + "conk.corridor.radius-meters"),
      config.getDouble(prefix + "conk.corridor.factor"))

  def conkWeightReport(config: Config): Option[java.nio.file.Path] =
    Some(config.getString(prefix + "conk.weight-report-file")).filterNot(_.isBlank).map(java.nio.file.Path.of(_))

  def conkBetweennessParameters(config: Config): (java.nio.file.Path, Double, Double) = {
    val file = config.getString(prefix + "conk.betweenness.score-file")
    val nodeFactor = config.getDouble(prefix + "conk.betweenness.node-factor")
    val linkFactor = config.getDouble(prefix + "conk.betweenness.link-factor")
    require(!file.isBlank, "CONK betweenness requires a precomputed score file")
    require(nodeFactor.isFinite && linkFactor.isFinite && nodeFactor >= 0.0 && linkFactor >= 0.0,
      "CONK betweenness factors must be finite and nonnegative")
    (java.nio.file.Path.of(file), nodeFactor, linkFactor)
  }

  def conkDemandParameters(config: Config): (Long, Double) = {
    val windowTicks = config.getLong(prefix + "conk.local-demand.window-ticks")
    val microFactor = config.getDouble(prefix + "conk.local-demand.micro-factor")
    require(windowTicks > 0, "CONK demand window must be positive")
    require(microFactor.isFinite && microFactor >= 1.0, "CONK MICRO factor must be finite and at least one")
    windowTicks -> microFactor
  }

  def read(config: Config): LoadBalanceSettings = {
    val strategyName = config.getString("htc.load-balance-manager.strategy")
    val strategyType = strategyName.toLowerCase(java.util.Locale.ROOT) match {
      case "hybrid"       => LoadBalanceStrategyEnum.Hybrid
      case "type-aware"   => LoadBalanceStrategyEnum.TypeAware
      case "geo-affinity" => LoadBalanceStrategyEnum.GeoAffinity
      case "default"      => LoadBalanceStrategyEnum.Default
      case "disabled"     => LoadBalanceStrategyEnum.Disabled
      case "conk"         => LoadBalanceStrategyEnum.Conk
      case other          => throw new IllegalArgumentException(s"Unknown load balancing strategy: $other")
    }

    val worldBounds =
        SpatialBounds(
          minX = config.getDouble("htc.load-balance-manager.world-bounds.min-x"),
          minY = config.getDouble("htc.load-balance-manager.world-bounds.min-y"),
          maxX = config.getDouble("htc.load-balance-manager.world-bounds.max-x"),
          maxY = config.getDouble("htc.load-balance-manager.world-bounds.max-y")
        )

    val strategyConfig =
        StrategyConfig(
          maxDepth = config.getInt("htc.load-balance-manager.quadtree.max-depth"),
          maxEntitiesPerShard =
            config.getInt("htc.load-balance-manager.quadtree.max-actors-per-shard"),
          minEntitiesPerShard =
            config.getInt("htc.load-balance-manager.quadtree.min-actors-per-shard"),
          loadThreshold = config.getDouble("htc.load-balance-manager.kdtree.load-threshold"),
          predictionWindowSeconds =
            config.getDouble("htc.load-balance-manager.prediction.prediction-window-seconds"),
          rebalanceIntervalSeconds =
            config.getDouble("htc.load-balance-manager.rebalance-interval-seconds"),
          enablePrediction = config.getBoolean("htc.load-balance-manager.prediction.enabled"),
          enableTwoToOneBalance =
            config.getBoolean("htc.load-balance-manager.quadtree.enable-two-to-one-balance"),
          maxConcurrentMigrations =
            config.getInt("htc.load-balance-manager.migration.max-concurrent"),
          flowVectorSamples =
            config.getInt("htc.load-balance-manager.prediction.flow-vector-samples"),
          geographicAffinityWeight =
            config.getDouble("htc.load-balance-manager.geo-affinity.weight"),
          initialSpatialDepth = config.getInt("htc.load-balance-manager.quadtree.initial-depth")
        )
    require(Seq(worldBounds.minX, worldBounds.minY, worldBounds.maxX, worldBounds.maxY,
      worldBounds.width, worldBounds.height, worldBounds.centerX, worldBounds.centerY).forall(_.isFinite) &&
      worldBounds.width > 0 && worldBounds.height > 0, "load balancing requires finite world bounds with positive extent")
    val metricsInterval = config.getDouble("htc.load-balance-manager.metrics.interval-seconds")
    require(metricsInterval.isFinite && metricsInterval > 0, "load metrics interval must be finite and positive")
    if (strategyType == LoadBalanceStrategyEnum.Conk) {
      conkParameters(config)
      conkWeighting(config)
    }
    LoadBalanceSettings(strategyName, strategyType, worldBounds, strategyConfig)
  }
}
