package org.interscity.htc
package core

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.Props
import org.apache.pekko.actor.{ActorSystem, DeadLetter}
import org.apache.pekko.cluster.Cluster
import org.apache.pekko.cluster.sharding.ClusterSharding
import org.htc.protobuf.core.entity.event.control.execution.StopSimulationEvent
import org.apache.pekko.management.scaladsl.PekkoManagement
import org.apache.pekko.management.cluster.bootstrap.ClusterBootstrap
import org.interscity.htc.core.actor.manager.SimulationManager
import org.interscity.htc.core.api.ConfigApiServer
import org.interscity.htc.core.listener.DeadLetterListener
import org.interscity.htc.core.metrics.MetricsServer
import org.interscity.htc.core.util.actor.ActorCreatorUtil.createSingletonManager
import org.interscity.htc.core.util.ManagerConstantsUtil.SIMULATION_MANAGER_ACTOR_NAME
import org.interscity.htc.core.util.{ManagerConstantsUtil, RuntimeMode, SimulationUtil}

import scala.concurrent.Await
import scala.concurrent.duration.Duration

object HyperbolicTimeChamber {

  def start(): Unit = {
    val bootstrap = core.api.SimulatorSettingsRegistry.effective
    if (bootstrap.hasPath("htc.simulation.config-file") &&
        bootstrap.getString("htc.simulation.config-file").nonEmpty)
      SimulationUtil.installLocalScenarioSettings(SimulationUtil.loadSimulationConfig())
    val metricsPort = core.api.SimulatorSettingsRegistry.effective.getInt("htc.metrics.port")
    core.metrics.MetricsServer.start(metricsPort)

    val baseConfig = ConfigFactory.load()
    val runtimeMode = RuntimeMode.from(baseConfig)
    require(
      runtimeMode == RuntimeMode.Cluster || !baseConfig.getBoolean("htc.load-balance-manager.enabled"),
      "htc.runtime.mode=single-node has no second node to balance to; set htc.load-balance-manager.enabled=false"
    )

    val system = runtimeMode match {
      case RuntimeMode.Cluster => ActorSystem("hyperbolic-time-chamber")
      case RuntimeMode.SingleNode =>
        ActorSystem(
          "hyperbolic-time-chamber",
          ConfigFactory
            .parseString("pekko.cluster.min-nr-of-members = 1\npekko.cluster.seed-nodes = []")
            .withFallback(baseConfig)
        )
    }
    RuntimeMode.fix(system, runtimeMode)

    ConfigApiServer.start(system)

    val deadLetterListener = system.actorOf(Props(new DeadLetterListener), "dead-letter-listener")
    system.eventStream.subscribe(deadLetterListener, classOf[DeadLetter])

    try {
      val simulationConfig = SimulationUtil.loadSimulationConfig()
      actor.manager.RandomSeedManager.initialize(simulationConfig)
      system.log.info(
        s"RandomSeedManager initialized using seed: ${simulationConfig.randomSeed.getOrElse("timestamp-based")}"
      )
    } catch {
      case e: Exception =>
        system.log.warning(
          s"It was not possible load random seed configuration for RandomSeedManager: ${e.getMessage}"
        )
        system.log.warning("RandomSeedManager will be initialized with timestamp-based seed")
    }

    if (runtimeMode == RuntimeMode.Cluster) {
      PekkoManagement(system).start()
      ClusterBootstrap(system).start()
    }

    val cluster = Cluster(system)
    if (runtimeMode == RuntimeMode.SingleNode) cluster.join(cluster.selfAddress)

    core.cluster.NodeIdentity.start(system)
    core.metrics.ExecutionTimingCollector(system)
    core.change.ChangeRuntime(system).node
    if (core.shared.SharedState.enabled(system)) core.shared.SharedState(system).node

    if (runtimeMode == RuntimeMode.Cluster) ClusterSharding(system)

    cluster.registerOnMemberUp {
      system.log.info(s"Member is up: ${cluster.selfMember}")
    }

    cluster.registerOnMemberRemoved {
      system.log.info(s"Member is removed: ${cluster.selfMember}")
    }

    try SimulationUtil.startShardsAtBoot(system, core.api.SimulationController.isApiWaitEnabled)
    catch {
      case scala.util.control.NonFatal(error) =>
        system.log.error(error, "[SIMULATION-FAILED] Shard startup rejected: {}", error.getMessage)
        MetricsServer.stop()
        system.terminate()
        throw error
    }

    if (runtimeMode == RuntimeMode.Cluster)
      actor.manager.loadbalance.migration.MigrationWindowSubscriber.startOnNode(system)

    val simulation = createSingletonManager(
      system = system,
      manager = Props(SimulationManager()),
      name = SIMULATION_MANAGER_ACTOR_NAME,
      terminateMessage = StopSimulationEvent()
    )

    Await.ready(system.whenTerminated, Duration.Inf)
  }
}
