package org.interscity.htc
package core.actor.manager.loadbalance.strategy

import core.enumeration.LoadBalanceStrategyEnum

/** Factory for creating balancing strategies based on configuration. */
object StrategyFactory {

  /** Creates a BalancingStrategy from the enum value.
    *
    * @param strategyType
    *   The strategy type from configuration
    * @return
    *   A per-entity strategy, if the selected mode uses one
    */
  def create(strategyType: LoadBalanceStrategyEnum): Option[BalancingStrategy] =
    strategyType match {
      case LoadBalanceStrategyEnum.Hybrid      => Some(new HybridStrategy())
      case LoadBalanceStrategyEnum.Default     => Some(new DefaultStrategy())
      case LoadBalanceStrategyEnum.GeoAffinity => Some(new GeoAffinityStrategy())
      case LoadBalanceStrategyEnum.TypeAware   => Some(new TypeAwareStrategy())
      case LoadBalanceStrategyEnum.Disabled    => None
      case LoadBalanceStrategyEnum.Conk        => None
    }

  /** Creates a BalancingStrategy from a str name.
    *
    * @param name
    *   Strategy name: "hybrid", "default", "disabled"
    * @return
    *   A new strategy instance, or None for disabled/unknown
    */
  def create(name: String): Option[BalancingStrategy] = {
    val normalized = name.trim.toLowerCase
    normalized match {
      case "hybrid"       => create(LoadBalanceStrategyEnum.Hybrid)
      case "default"      => create(LoadBalanceStrategyEnum.Default)
      case "geo-affinity" => create(LoadBalanceStrategyEnum.GeoAffinity)
      case "geo_affinity" => create(LoadBalanceStrategyEnum.GeoAffinity)
      case "type-aware"   => create(LoadBalanceStrategyEnum.TypeAware)
      case "type_aware"   => create(LoadBalanceStrategyEnum.TypeAware)
      case "disabled"     => create(LoadBalanceStrategyEnum.Disabled)
      case _              => None
    }
  }
}
