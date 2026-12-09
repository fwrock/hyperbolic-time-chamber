package org.interscity.htc
package model.mobility.util

import core.types.Tick
import core.util.SimulationUtil

/** Shared simulation configuration for all vehicle actors.
  *
  * Provides lazy-loaded simulation limits to prevent vehicles from running indefinitely past the
  * configured simulation end time.
  */
object VehicleSimulationConfig {

  /** MESO: the vehicle moves to the next link at the tick it leaves the previous one (`t' = t`) instead of one tick later.
    * Read from `htc.meso.immediate-node-transfer` or the `HTC_MESO_IMMEDIATE_NODE_TRANSFER` environment variable (default ON; set false to restore the one-tick dwell).
    */
  def mesoImmediateNodeTransfer: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.meso.immediate-node-transfer")
    catch { case _: Exception => !sys.env.get("HTC_MESO_IMMEDIATE_NODE_TRANSFER").exists(_.equalsIgnoreCase("false")) }

  /** MESO: carry the tick-rounding remainder of a link traversal into the next link instead of rounding every link up (default off).
    * Read from `htc.meso.carry-rounding` or the `HTC_MESO_CARRY_ROUNDING` environment variable (default ON; set false to round every link up).
    */
  def mesoCarryRounding: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.meso.carry-rounding")
    catch { case _: Exception => !sys.env.get("HTC_MESO_CARRY_ROUNDING").exists(_.equalsIgnoreCase("false")) }

  /** MESO: the Link schedules the Car's wake at the end of a link traversal instead of the Car doing it after the
    * Link's reply. Needs the direct conservative runtime with the Car and the Link on the same time manager
    * (single-node). Read from `htc.mobility.delegated-entry-scheduling` or `HTC_MOBILITY_DELEGATED_ENTRY_SCHEDULING` (default off).
    */
  lazy val delegatedEntryScheduling: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.delegated-entry-scheduling")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_DELEGATED_ENTRY_SCHEDULING").exists(_.equalsIgnoreCase("true")) }

  /** MICRO exits are timed by physics; delegate the boundary exchange without predicting an exit tick. */
  lazy val microDelegatedScheduling: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.micro-delegated-scheduling")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_MICRO_DELEGATED_SCHEDULING").exists(_.equalsIgnoreCase("true")) }

  /** A Car leaving a plain MESO link does not wait for the Link's reply: the reply only repeats the link length
    * the Car stored at entry. Read from `htc.mobility.leave-without-reply` or `HTC_MOBILITY_LEAVE_WITHOUT_REPLY`
    * (default off). Links with MESO capacity and every other vehicle type keep the request/reply exchange.
    */
  lazy val leaveWithoutReply: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.leave-without-reply")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LEAVE_WITHOUT_REPLY").exists(_.equalsIgnoreCase("true")) }

  /** On a plain MESO link the Link owns the vehicle's exit event: it schedules itself for the exit tick and answers the
    * entry request then, instead of answering at entry and waking the vehicle. Read from `htc.mobility.link-owned-exit`
    * or `HTC_MOBILITY_LINK_OWNED_EXIT` (default off). Needs the direct conservative runtime.
    */
  lazy val linkOwnedExit: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.link-owned-exit")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_OWNED_EXIT").exists(_.equalsIgnoreCase("true")) }

  /** With the Link owning the exit, the Link also asks the Node for the crossing at the exit tick, and answers the vehicle
    * once with the entry data and the Node's reply together. Read from `htc.mobility.link-requests-access` or
    * `HTC_MOBILITY_LINK_REQUESTS_ACCESS` (default off); only has effect when `linkOwnedExit` is on.
    */
  lazy val linkRequestsAccess: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.link-requests-access")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_REQUESTS_ACCESS").exists(_.equalsIgnoreCase("true")) }

  /** With the Link asking the Node, a green grant with capacity makes the Link perform the vehicle's exit itself, so the
    * vehicle sends no `LeaveLinkData`. Read from `htc.mobility.link-leaves-at-grant` or
    * `HTC_MOBILITY_LINK_LEAVES_AT_GRANT` (default off); only has effect when `linkRequestsAccess` is on.
    */
  lazy val linkLeavesAtGrant: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.link-leaves-at-grant")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_LEAVES_AT_GRANT").exists(_.equalsIgnoreCase("true")) }

  /** With the Link asking the Node, the Node may hand an approach Link a quota of the destination's spare capacity that the
    * Link spends on later exits without asking, while the destination has ample spare slots. Read from
    * `htc.mobility.link-permits` or `HTC_MOBILITY_LINK_PERMITS` (default off); needs `linkRequestsAccess`.
    */
  lazy val linkPermits: Boolean =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getBoolean("htc.mobility.link-permits")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_PERMITS").exists(_.equalsIgnoreCase("true")) }

  /** Largest quota granted to one approach Link at a time. */
  lazy val linkPermitMaxBudget: Int =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getInt("htc.mobility.link-permits-max-budget")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_PERMITS_MAX_BUDGET").flatMap(_.toIntOption).getOrElse(8) }

  /** Fraction of a destination's capacity that is never put in quotas: below it the Node serves every request itself. */
  lazy val linkPermitReserveFraction: Double =
    try org.interscity.htc.core.api.SimulatorSettingsRegistry.effective.getDouble("htc.mobility.link-permits-reserve-fraction")
    catch { case _: Exception => sys.env.get("HTC_MOBILITY_LINK_PERMITS_RESERVE_FRACTION").flatMap(_.toDoubleOption).getOrElse(0.25) }

  /** Simulation end tick - used only when extendSimulationIfPendingEventsAfterEnd is false. When
    * extension is enabled, vehicles are allowed to finish their trips naturally.
    */
  lazy val simulationEndTick: Tick =
    try {
      val config = SimulationUtil.loadSimulationConfig()
      config.duration
    } catch {
      case _: Exception => 86400L // Default: 24 hours in seconds
    }

  /** Whether the simulation should extend beyond the configured duration to allow pending vehicles
    * to complete their trips.
    */
  lazy val extendSimulationIfPendingEventsAfterEnd: Boolean =
    try {
      val config = SimulationUtil.loadSimulationConfig()
      config.extendSimulationIfPendingEventsAfterEnd
    } catch {
      case _: Exception => false
    }

  /** Micro emission strategy — shared across all vehicle actors (pure strategy, no state).
    * Configured via simulation.modelPlugins["emission"]["microModel"] (e.g. "virginia_tech_micro").
    */
  lazy val microEmissionStrategy: org.interscity.htc.model.mobility.support.emission.MicroEmissionStrategy =
    try {
      val pluginParams = SimulationUtil.loadSimulationConfig().modelPlugins.getOrElse("emission", Map.empty)
      org.interscity.htc.model.mobility.support.emission.MicroEmissionStrategy.fromConfigKey(
        pluginParams.getOrElse("microModel", "none"),
        pluginParams
      )
    } catch {
      case _: Exception => org.interscity.htc.model.mobility.support.emission.MicroEmissionStrategy.none
    }

  /** Meso emission strategy — shared across all vehicle actors (pure strategy, no state).
    * Configured via simulation.modelPlugins["emission"]["mesoModel"] (e.g. "copert").
    */
  lazy val mesoEmissionStrategy: org.interscity.htc.model.mobility.support.emission.MesoEmissionStrategy =
    try {
      val pluginParams = SimulationUtil.loadSimulationConfig().modelPlugins.getOrElse("emission", Map.empty)
      org.interscity.htc.model.mobility.support.emission.MesoEmissionStrategy.fromConfigKey(
        pluginParams.getOrElse("mesoModel", "none"),
        pluginParams
      )
    } catch {
      case _: Exception => org.interscity.htc.model.mobility.support.emission.MesoEmissionStrategy.none
    }
}
