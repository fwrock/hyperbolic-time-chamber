package org.interscity.htc.model.civil.entity.state

import com.typesafe.config.Config
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.disruption.*

enum CivilOccupancyCount:
  case ActivePresent, AllPresent

final case class CivilRoadTarget(linkId: Long, actorType: CreationTypeEnum = CreationTypeEnum.LoadBalancedDistributed)

final case class CivilRoadRule(
  id: String,
  @JsonDeserialize(contentAs = classOf[java.lang.Long]) nodeIds: List[Long],
  targets: List[CivilRoadTarget],
  activationCount: Int = 10,
  clearanceCount: Int = 5,
  activationHoldTicks: Long = 0L,
  clearanceHoldTicks: Long = 0L,
  minimumActiveTicks: Long = 0L,
  count: CivilOccupancyCount = CivilOccupancyCount.ActivePresent,
  restriction: RoadRestriction = RoadRestriction(closeEntry = true)
) {
  require(id.nonEmpty && nodeIds.nonEmpty && targets.nonEmpty, "civil road rule needs an ID, sites and targets")
  require(targets.map(_.linkId).distinct.size == targets.size, "duplicate target link in civil road rule")
  require(activationCount > 0 && clearanceCount >= 0 && clearanceCount < activationCount,
    "civil road clearance threshold must be below its positive activation threshold")
  require(activationHoldTicks >= 0 && clearanceHoldTicks >= 0 && minimumActiveTicks >= 0, "negative civil road hold time")
}

final case class CivilRoadConfig(enabled: Boolean = false, intervalTicks: Long = 10L, beginTick: Long = 0L,
  endTick: Long = 86400L, activationDelayTicks: Long = 1L, leaseTicks: Long = 30L,
  retryRejectedUpdates: Boolean = false, rules: List[CivilRoadRule] = Nil) {
  require(intervalTicks > 0 && beginTick >= 0 && endTick > beginTick, "invalid civil road evaluation timing")
  require(activationDelayTicks >= 1 && leaseTicks > activationDelayTicks &&
    BigInt(leaseTicks) >= BigInt(intervalTicks) + activationDelayTicks, "civil road lease must cover the update interval and activation delay")
  require(BigInt(endTick) + leaseTicks <= Long.MaxValue, "civil road effect time would overflow the simulation clock")
  require(!enabled || rules.nonEmpty, "enabled civil road coupling needs rules")
  require(rules.map(_.id).distinct.size == rules.size, "duplicate civil road rule ID")
}

object CivilRoadConfig {
  def fromConfig(root: Config): CivilRoadConfig = {
    import scala.jdk.CollectionConverters.*
    val c = root.withFallback(org.interscity.htc.core.util.scenario.ScenarioDefaults.config).getConfig("htc.civil.road-coupling")
    CivilRoadConfig(c.getBoolean("enabled"), c.getLong("interval-ticks"), c.getLong("begin-tick"),
      c.getLong("end-tick"), c.getLong("activation-delay-ticks"), c.getLong("lease-ticks"),
      c.getBoolean("retry-rejected-updates"), c.getConfigList("rules").asScala
        .map(rule => JsonUtil.convertValue[CivilRoadRule](rule.root().unwrapped())).toList)
  }
}

final case class CivilRoadRuleState(active: Boolean = false, activatedTick: Option[Long] = None,
  aboveSince: Option[Long] = None, belowSince: Option[Long] = None, revision: Long = 0L, disabledByError: Boolean = false)
final case class CivilRoadApplied(active: Boolean, revision: Long)
final case class CivilRoadPending(ruleId: String, target: CivilRoadTarget, update: OwnedDisruptionUpdate)
