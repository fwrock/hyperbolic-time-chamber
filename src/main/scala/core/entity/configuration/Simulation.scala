package org.interscity.htc
package core.entity.configuration

import core.enumeration.TimeManagerTypeEnum
import core.types.Tick
import com.fasterxml.jackson.databind.annotation.JsonDeserialize

import java.time.LocalDateTime

case class Simulation(
  name: String,
  description: String,
  id: Option[String] = None,
  startTick: Tick,
  endTick: Option[Tick] = None,
  startRealTime: LocalDateTime,
  timeUnit: String,
  timeStep: Long,
  // Scala 3 erases this Option's numeric content type; browser JSON sends 1.0 as integer 1.
  @JsonDeserialize(contentAs = classOf[java.lang.Double])
  tickDuration: Option[Double] = None,
  duration: Tick,
  /** Which synchronization strategy every simulation entity's LTM pool uses for this run — one of
    * `TimeManagerTypeEnum`'s values. Defaults to the conservative `SelectiveBarrier` strategy
    * (today's only reachable behavior); set to `TimeManagerTypeEnum.TIME_WARP` to run this
    * scenario under optimistic synchronization instead. See `docs/TIME_WARP_DESIGN.md`.
    */
  timeManagerType: String = TimeManagerTypeEnum.DISCRETE_EVENT,
  extendSimulationIfPendingEventsAfterEnd: Boolean = false,
  enableDynamicModeChoice: Boolean = false,
  /** When set, overrides `modeChoiceWeights.includedModes` for every Person in the simulation.
    * Accepts any subset of: "car", "bicycle", "motorcycle", "bus", "subway", "walk".
    * If absent, each Person uses its own `modeChoiceWeights.includedModes` (or the class default).
    */
  modeChoiceIncludedModes: Option[List[String]] = None,
  randomSeed: Option[Long] = None,
  cityMapFile: Option[String] = None,
  transitMapFile: Option[String] = None,
  transitRoutesFile: Option[String] = None,
  actorsDataSources: List[ActorDataSource] = List.empty,
  /** Optional list of short class names (e.g. "hybrid.actor.BusStop") whose actors should
    * automatically participate in the post-load registration phase, without needing the flag in
    * their individual data files. Useful when the scenario was generated before the flag was
    * introduced and regenerating would take too long.
    */
  postLoadRegistrationClasses: List[String] = List.empty,
  /** Optional list of short actor class names (e.g. "hybrid.actor.Bus", "hybrid.actor.Subway")
    * whose shard regions must be pre-registered at startup on every cluster node even though no
    * initial instances appear in actorsDataSources. Required for any actor type that is created
    * dynamically at runtime (e.g. Bus spawned by BusStation, Subway spawned by SubwayStation):
    * Pekko Cluster Sharding requires the shard region to exist on ALL nodes before any message
    * can be routed to it.
    */
  dynamicActorTypes: List[String] = List.empty,
  /** Optional list of warm-up targets to invoke before simulation ticks start.
    * Format: "fully.qualified.ObjectName#methodName" (methodName defaults to "warmUp").
    * Each target runs on the io-dispatcher before [[StartSimulationTimeEvent]] is sent.
    * Merged with targets from application.conf [[htc.warmup.targets]].
    * Example: "org.interscity.htc.model.hybrid.util.CityMapUtil#warmUp"
    */
  warmupTargets: List[String] = List.empty,
  calculationCache: Option[CalculationCacheConfig] = None,
  /** Plugin configuration map — keys are model names (e.g. "emission", "carFollowing"),
    * values are free-form str params consumed by each model's factory.
    * Example: {"emission": {"model": "vt_micro", "co2_per_ml": "2.35"}}
    */
  modelPlugins: Map[String, Map[String, String]] = Map.empty,
  /** Optional partial simulation: load only a selection of the units. Absent = full simulation. */
  partial: Option[PartialSimulation] = None,
  /** Optional what-if modifications applied while loading (before the partial filter). */
  modifications: Option[ModificationsSimulation] = None,
  loadFilter: Option[LoadFilterSimulation] = None,
  /** Optional HTC configuration overrides (nested objects or fully qualified htc.* keys).
    * Omitted settings retain application.conf/environment defaults. Installed on every JVM
    * before startup consumers; API overrides take priority. Actor state remains in its sources.
    */
  settings: Map[String, Any] = Map.empty,
  /** Normalized structured inputs retain ownership when transmitted to another JVM. */
  executionSettings: Map[String, Any] = Map.empty,
  requiredModelNamespace: Option[String] = None,
  modelInstances: Vector[core.modelbinding.ModelInstance] = Vector.empty,
  globalDataSources: Vector[core.modelbinding.GlobalResource] = Vector.empty
)
