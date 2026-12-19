package org.interscity.htc
package core.actor.manager.time

import core.api.SimulatorSettingsRegistry
import core.metrics.core.{SimulationMetricSet, SimulationMetrics}
import core.entity.event.{FinishEvent, SpontaneousEvent}
import core.entity.event.control.execution.TimeManagerRegisterEvent
import core.entity.event.control.load.*
import core.entity.event.control.loadbalance.{MigrationCompleteNotifyEvent, MigrationSafeEvent, RequestMigrationPauseEvent}
import core.runtime.EventOrder
import core.runtime.accounting.*
import core.runtime.conservative.*
import core.runtime.conservative.partition.PartitionOwners
import core.actor.manager.time.partition.NodeLocalTimeManager
import core.types.Tick
import core.util.ManagerConstantsUtil.{GLOBAL_TIME_MANAGER_ACTOR_NAME, REPORT_MANAGER_ACTOR_NAME}

import org.apache.pekko.actor.{ActorRef, ExtendedActorSystem, Props, Terminated}
import org.apache.pekko.cluster.{Cluster, MemberStatus}
import org.htc.protobuf.core.entity.actor.Identify
import org.htc.protobuf.core.entity.event.communication.ScheduleEvent
import org.htc.protobuf.core.entity.event.control.execution.{StartSimulationTimeEvent, StopSimulationEvent}
import org.interscity.htc.core.util.actor.ActorCreatorUtil

import scala.collection.mutable
import scala.util.control.NonFatal

/** Global agreement is once per causal batch; model traffic remains between LTMs. */
class ChannelClosedGlobalTimeManager(duration: Tick, extendAfterEnd: Boolean, manager: ActorRef)
  extends GlobalTimeManagerBase(duration, manager, GLOBAL_TIME_MANAGER_ACTOR_NAME) {
  private val epoch = java.util.UUID.randomUUID().toString
  private val workers = mutable.Set.empty[ActorRef]
  // Ownership uses one fixed order for the run, including progressive enrollment and births.
  private var membership = Vector.empty[ActorRef]
  private val known = mutable.Set.empty[LogicalProcessId]
  private val birthReservations = mutable.Map.empty[LogicalProcessId, RuntimeBirthOrigin]
  private val waitingJoins = mutable.ArrayBuffer.empty[JoinRuntime]
  private val ready = mutable.Map.empty[ActorRef, ConservativeReady]
  private var pending = Set.empty[ActorRef]
  private var usedSinks = Set.empty[ActorRef]
  private var pendingStart: Option[StartSimulationTimeEvent] = None
  private var started = false
  private var round = 0L
  private var lastStage: Option[(Long, Long)] = None
  private var directInitialized = false
  private var horizon = Long.MaxValue - 1L
  private var truncated = false
  private enum Phase { case Loading, Collecting, Executing, Changing, WaitingInput, Paused, FreezingMigration, Migrating, ResumingMigration, Stopping, Draining, Failed, Finished }
  import Phase.*
  private var phase = Loading
  private val changes = new core.change.ChangeSchedule
  private var changeOwner: Option[(String, ActorRef)] = None
  private var changing: Option[(String, Long)] = None
  private var lastChangeTick: Option[Long] = None
  private var resolvingChange: Option[(Long, Set[ActorRef], Set[ActorRef])] = None
  private var producer: Option[ActorRef] = None
  private var loadedThrough = Long.MaxValue
  private var inputClosed = true
  private var lookAhead = 1000L
  private var loadingRequested = false
  private var pendingMigration: Option[RequestMigrationPauseEvent] = None
  private var migration: Option[(String, RequestMigrationPauseEvent)] = None
  private val migrationMembers = mutable.Map.empty[ActorRef, Vector[ConservativeMigrationMember]]
  private var migrationFreezeNanos = 0L
  private var migrationFrozenNanos = 0L
  private var migrationResumeNanos = 0L
  private var lastMetricTick: Option[Tick] = None
  private var lastTickBroadcastNanos = 0L
  private var inputWaitStartedNanos = 0L

  protected def simulationMetrics: SimulationMetricSet = SimulationMetrics
  protected lazy val nodeLocalScheduling: Boolean = {
    TimeManagerSchedulingStrategy.fromConfig(config).useNodeLocal(directInteractions,
      core.actor.manager.loadbalance.strategy.LoadBalanceSettings.liveBalancingEnabled(config))
  }
  private lazy val nodeLocalNodeCount: Int = {
    val requested = SimulatorSettingsRegistry.getInt("htc.time-manager.node-local.nodes", config)
    require(requested >= 0, "node-local node count must be nonnegative")
    if (requested > 0) requested
    else {
      val count = Cluster(context.system).state.members.count(_.status == MemberStatus.Up)
      require(count > 0, "node-local automatic membership requires an Up cluster cohort")
      count
    }
  }
  protected def expectedWorkers: Int =
    if (nodeLocalScheduling) nodeLocalNodeCount
    else SimulatorSettingsRegistry.getInt("htc.time-manager.total-instances", config)
  protected lazy val reportManagerRef: ActorRef = createSingletonProxy(REPORT_MANAGER_ACTOR_NAME)
  override protected def runtimeCoordinatorForActors: Option[ActorRef] = Some(self)
  protected lazy val directInteractions: Boolean = {
    val selected = SimulatorSettingsRegistry.getString("htc.time-manager.conservative-transport", config)
    require(Set("channel-closed", "direct").contains(selected), "unknown conservative transport")
    selected == "direct"
  }
  override protected def localTimeManagerProps(): Props =
    if (nodeLocalScheduling) {
      require(directInteractions, "node-local-tick requires conservative-transport=direct")
      val count = SimulatorSettingsRegistry.getInt("htc.time-manager.node-local.workers-per-node", config)
      require(count > 0, "node-local worker count must be positive")
      NodeLocalTimeManager.props(duration, manager, self, count)
    } else if (directInteractions) DirectConservativeLocalTimeManager.props(duration, manager, self)
    else ChannelAwareLocalTimeManager.props(duration, manager, self)
  override protected def createTimeManagersPool(): Unit = {
    if (!nodeLocalScheduling) super.createTimeManagersPool()
    else {
      require(expectedWorkers > 0, "node-local node count must be positive")
      require(!core.actor.manager.loadbalance.strategy.LoadBalanceSettings.liveBalancingEnabled(config),
        "node-local-tick requires live load balancing disabled")
      timeManagersPool = ActorCreatorUtil.createRouterPool(
        context, context.system, localTimeManagerProps(), "node-local-time-managers", expectedWorkers, 1)
      simulationManager ! TimeManagerRegisterEvent(timeManagersPool, runtimeCoordinatorForActors)
    }
  }
  override def onStart(): Unit = protect { createTimeManagersPool() }

  private def physicalAddress(ref: ActorRef): org.apache.pekko.actor.Address =
    if (ref.path.address.hasLocalScope) context.system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
    else ref.path.address

  private def join(event: JoinRuntime): Unit = {
    val id = LogicalProcessId(event.identity.classType, event.identity.id)
    require(!known.contains(id), s"duplicate conservative LP $id")
    val birth = event.birth.exists(origin => birthReservations.get(id).contains(origin))
    require(!started || phase == WaitingInput || (birth && phase == Executing), "unannounced actor creation during execution")
    require(!started || lastStage.forall(s => if (birth) event.startTick >= s._1 else event.startTick > s._1),
      "new LP below conservative frontier")
    if (birth) require(event.initialWake.isEmpty && event.startTick == event.birth.get.tick, "invalid inert child enrollment")
    known.add(id)
    val owner = if (nodeLocalScheduling && birth) {
      // A child's JVM is chosen by sharding after authorization, but its owner must be known to the
      // parent's node beforehand, so births use the fixed hash owner (possibly remote from the actor).
      membership(Math.floorMod(id.hashCode(), membership.size))
    } else if (nodeLocalScheduling) {
      val local = membership.filter(ref => physicalAddress(ref) == physicalAddress(event.ref))
      require(local.size == 1, s"expected one scheduler on LP node ${physicalAddress(event.ref)}")
      local.head
    } else membership(Math.floorMod(id.hashCode(), membership.size))
    if (nodeLocalScheduling) membership.foreach(_ ! PartitionOwners(epoch, id, owner))
    owner ! RegisterConservativeProcess(epoch, self, event)
  }
  private def fail(error: Throwable): Unit = if (phase != Failed && phase != Finished) {
    finishExecutionTiming(failed = true)
    finishRebalanceTiming(failed = true)
    phase = Failed
    logError(s"[CONSERVATIVE-FAILED] ${error.getMessage}")
    changeOwner.foreach(_._2 ! RuntimeFailure(error.toString))
    workers.foreach(_ ! RuntimeFailure(error.getMessage))
    manager ! RuntimeFailure(error.getMessage)
  }
  private def protect(body: => Unit): Unit = try body catch { case NonFatal(e) => fail(e) }

  override def handleEvent: Receive = {
    case core.change.ChangeWire.ResolveEntity(run, revision, target) if changeOwner.contains(run -> sender()) =>
      if (Set(Failed, Finished, Stopping, Draining, Loading, FreezingMigration, Migrating, ResumingMigration).contains(phase))
        sender() ! core.change.ChangeWire.TargetResolved(revision, None, Some("runtime is not ready for entity changes"))
      else if (resolvingChange.nonEmpty) sender() ! core.change.ChangeWire.TargetResolved(revision, None, Some("entity resolution already pending"))
      else {
        resolvingChange = Some((revision, workers.toSet, Set.empty))
        workers.foreach(_ ! core.change.ChangeWire.LookupEntity(revision, target))
      }
    case core.change.ChangeWire.EntityLocation(revision, ref) if workers(sender()) =>
      resolvingChange.filter(r => r._1 == revision && r._2(sender())).foreach { case (_, waiting, found) =>
        val remaining = waiting - sender()
        val locations = found ++ ref
        if (remaining.nonEmpty) resolvingChange = Some((revision, remaining, locations))
        else {
          resolvingChange = None
          val error = Option.when(locations.size != 1)("entity is missing or has multiple runtime owners")
          changeOwner.foreach(_._2 ! core.change.ChangeWire.TargetResolved(revision, locations.headOption, error))
        }
      }
    case core.change.ChangeWire.BindScheduler(run) =>
      if (changeOwner.forall(_ == (run -> sender())) && !Set(Failed, Finished, Stopping, Draining).contains(phase)) {
        changeOwner = Some(run -> sender()); context.watch(sender())
        sender() ! core.change.ChangeWire.SchedulerBound(run)
      } else sender() ! core.change.ChangeWire.ScheduleRejected("", "change scheduler cannot be bound")
    case core.change.ChangeWire.Schedule(run, id, tick) =>
      try {
        require(changeOwner.contains(run -> sender()), "unbound change scheduler")
        require(!Set(Failed, Finished, Stopping, Draining).contains(phase), "execution has ended")
        val minimum = math.max(if (started) initialTick else 0L, lastChangeTick.getOrElse(0L))
        changes.reserve(id, tick, lastStage.map(_._1), minimum, horizon)
        sender() ! core.change.ChangeWire.Scheduled(id)
      } catch { case NonFatal(e) => sender() ! core.change.ChangeWire.ScheduleRejected(id, e.getMessage) }
    case core.change.ChangeWire.Complete(run, id, error) if changeOwner.contains(run -> sender()) => protect {
      if (phase == Changing && changing.exists(_._1 == id)) {
        require(error.isEmpty, error.getOrElse(""))
        changing = None
        if (isPaused) phase = Paused else collect()
      }
    }
    case Terminated(ref) if changeOwner.exists(_._2 == ref) => fail(new IllegalStateException("change manager lost"))
    case _ if phase == Failed || phase == Finished => ()
    case JoinRuntimeManager(ref) => protect {
      require(sender() == ref && !started, "time-manager membership changed during execution")
      workers.add(ref)
      context.watch(ref)
      require(workers.size <= expectedWorkers, "unexpected conservative worker")
      if (workers.size == expectedWorkers) {
        membership = workers.toVector.sortBy(_.path.toString)
        val update = ConservativeMembership(epoch, membership)
        workers.foreach(_ ! update)
        waitingJoins.foreach(join)
        waitingJoins.clear()
        maybeStart()
      }
    }
    case event: JoinRuntime => protect {
      require(sender() == event.ref, "LP registration sender mismatch")
      if (workers.size < expectedWorkers) waitingJoins += event else join(event)
    }
    case RequestRuntimeBirth(run, target, origin) => protect {
      require(run == epoch && phase == Executing && known.contains(origin.parent), "birth outside conservative execution")
      require(membership(Math.floorMod(target.hashCode(), membership.size)) == sender() &&
        lastStage.forall(origin.tick >= _._1), "invalid conservative birth authority/frontier")
      require(!known.contains(target) && !birthReservations.contains(target), "duplicate birth reservation")
      birthReservations(target) = origin
      sender() ! AuthorizeRuntimeBirth(epoch, target, origin)
    }
    case event: RegisterProgressiveLoadManagerEvent => protect {
      require(!started && producer.isEmpty, "input producer registered after startup")
      producer = Some(event.progressiveLoadManager)
      inputClosed = false
      loadedThrough = Long.MinValue
      lookAhead = event.lookAheadTicks
      event.ackTo.foreach(_ ! ProgressiveLoadManagerRegisteredEvent(lookAhead))
    }
    case _: TickWindowReady if inputClosed && producer.nonEmpty => ()
    case event: TickWindowReady => protect {
      require(event.readyUpToTick >= loadedThrough, "input frontier regression")
      loadedThrough = event.readyUpToTick
      if (loadedThrough == Long.MaxValue) inputClosed = true
      loadingRequested = false
      if (inputWaitStartedNanos != 0L) {
        core.metrics.core.ProgressiveLoadingMetrics.blockedWaitDurationSeconds
          .observe((System.nanoTime() - inputWaitStartedNanos) / 1e9)
        inputWaitStartedNanos = 0L
      }
      if (!started) maybeStart()
      else if (phase == WaitingInput) collect()
    }
    case _: ProgressiveLoadingCompleteEvent =>
      self ! TickWindowReady(Long.MaxValue, 0L)
    case event: StartSimulationTimeEvent => startSimulation(event)
    case event: RequestMigrationPauseEvent => protect {
      require(!nodeLocalScheduling, "node-local-tick does not support live migration")
      require((started || pendingStart.nonEmpty) && event.requester == sender() && event.shardIds.nonEmpty &&
        event.targetNodes.keySet == event.shardIds && event.requestId.nonEmpty, "invalid conservative migration pause request")
      if (Set(Stopping, Draining).contains(phase)) event.requester ! ConservativeMigrationDeclined(event.requestId)
      else {
        require(pendingMigration.isEmpty, "overlapping migration request")
        pendingMigration = Some(event)
        if (phase == Migrating) {
          require(migration.exists(_._2.requester == sender()), "migration controller changed")
          resumeMigration()
        } else if (phase == ResumingMigration)
          require(migration.exists(_._2.requester == sender()), "migration controller changed")
        else if (phase == Paused) freezeMigration()
        else require(Set(Collecting, Executing, Changing, WaitingInput).contains(phase), "migration outside a live conservative run")
      }
    }
    case event: ConservativeMigrationFrozen => protect {
      require(workers.contains(sender()), "migration cohort from unknown worker")
      if (phase == FreezingMigration && migration.exists(_._1 == event.requestId) && event.epoch == epoch &&
        pending.contains(sender())) {
        require(event.members.forall(_.owner == sender()), "migration cohort owner mismatch")
        migrationMembers(sender()) = event.members
        pending -= sender()
        if (pending.isEmpty) {
          val cohort = migrationMembers.valuesIterator.flatten.toVector.sortBy(m => (m.id.model, m.id.id))
          require(cohort.map(_.id).distinct.size == cohort.size, "duplicate live migration LP")
          phase = Migrating
          val (id, request) = migration.get
          finishSynchronizationTiming()
          migrationFrozenNanos = System.nanoTime()
          logInfo(s"[MIGRATION-TIMING] request=$id phase=frozen elapsedNanos=${migrationFrozenNanos - migrationFreezeNanos}")
          request.requester ! MigrationSafeEvent(localTickOffset, Some(cohort), id)
        }
      }
    }
    case event: MigrationCompleteNotifyEvent => protect {
      if (phase == Migrating && migration.exists { case (id, request) => id == event.requestId && request.requester == sender() })
        resumeMigration()
    }
    case event: ConservativeMigrationResumed => protect {
      require(workers.contains(sender()), "migration resume from unknown worker")
      if (phase == ResumingMigration && event.epoch == epoch && migration.exists(_._1 == event.requestId)) {
        pending -= sender()
        if (pending.isEmpty) {
          val now = System.nanoTime()
          logInfo(s"[MIGRATION-TIMING] request=${event.requestId} phase=resumed totalNanos=${now - migrationFreezeNanos} freezeNanos=${migrationFrozenNanos - migrationFreezeNanos} relocationNanos=${migrationResumeNanos - migrationFrozenNanos} resumeNanos=${now - migrationResumeNanos}")
          finishSynchronizationTiming()
          finishRebalanceTiming()
          migration = None
          migrationMembers.clear()
          if (pendingMigration.nonEmpty) freezeMigration()
          else if (isPaused) phase = Paused else collect()
        }
      }
    }
    case event: ConservativeReady => protect {
      require(workers.contains(sender()), "frontier from unregistered worker")
      if (phase == Collecting && event.round == round) {
        ready(sender()) = event
        if (ready.size == workers.size) { finishSynchronizationTiming(); chooseBatch() }
      }
    }
    case ConservativeBatchComplete(id) => protect {
      require(workers.contains(sender()), "completion from unregistered worker")
      if (phase == Executing && id == round) {
        pending -= sender()
        if (pending.isEmpty) {
          if (pendingMigration.nonEmpty) freezeMigration() else if (isPaused) phase = Paused else collect()
        }
      }
    }
    case ConservativeRuntimeStopped(id, sinks) => protect {
      require(workers.contains(sender()), "retirement from unregistered worker")
      if (phase == Stopping && id == round) {
        pending -= sender()
        usedSinks ++= sinks
        if (pending.isEmpty) {
          finishSynchronizationTiming()
          phase = Draining
          reportManagerRef ! DrainRuntimeReports(round, self, usedSinks)
        }
      }
    }
    case RuntimeReportsFlushed(id, error) if phase == Draining && id == round => protect {
      error.foreach(e => throw new IllegalStateException(e))
      finishExecutionTiming()
      phase = Finished
      logInfo(s"[CONSERVATIVE-COMPLETE] tick=$localTickOffset status=${if (truncated) "horizon-truncated" else "completed"}")
      manager ! StopSimulationEvent()
    }
    case Terminated(ref) if workers.contains(ref) => fail(new IllegalStateException(s"conservative worker lost: $ref"))
    case RuntimeFailure(reason) => fail(new IllegalStateException(reason))
    case _: TimeManagerRegisterEvent => ()
    case event => super.handleEvent(event)
  }

  protected def startSimulation(event: StartSimulationTimeEvent): Unit = protect {
    require(!started && pendingStart.isEmpty, "conservative runtime already started")
    pendingStart = Some(event)
    initialTick = event.startTick
    horizon = if (extendAfterEnd) Long.MaxValue - 1L else Math.addExact(initialTick, duration)
    changes.rejectOutside(initialTick, horizon).foreach(id => changeOwner.foreach(_._2 !
      core.change.ChangeWire.ScheduleRejected(id, "change tick outside the execution horizon")))
    if (!inputClosed && !loadingRequested) requestInput(initialTick)
    maybeStart()
  }
  private def requestInput(from: Long): Unit = {
    require(producer.nonEmpty && !loadingRequested, "overlapping input request")
    phase = WaitingInput
    loadingRequested = true
    if (started) inputWaitStartedNanos = System.nanoTime()
    producer.get ! TickWindowRequest(from, Math.addExact(from, lookAhead))
  }
  private def maybeStart(): Unit = if (!started && pendingStart.nonEmpty && workers.size == expectedWorkers &&
    (inputClosed || loadedThrough >= initialTick)) {
    started = true
    core.api.SimulationController.markRunning()
    startTime = System.currentTimeMillis()
    simulationMetrics.configuredDuration.set(duration.toDouble)
    simulationMetrics.currentTick.set(initialTick.toDouble)
    simulationMetrics.simulationProgress.set(0.0)
    beginExecutionTiming()
    pendingStart = None
    collect()
  }
  private def collect(): Unit = {
    beginSynchronizationTiming()
    phase = Collecting
    round = Math.addExact(round, 1L)
    ready.clear()
    workers.foreach(_ ! CollectConservativeReady(round))
  }
  private def chooseBatch(): Unit = {
    if (pendingMigration.nonEmpty) { freezeMigration(); return }
    if (isPaused) { phase = Paused; return }
    val next = ready.valuesIterator.flatMap(_.next).minOption
    val nextTick = (next.map(_.tick).toVector ++ changes.next).minOption
    if (!inputClosed && (nextTick.isEmpty || nextTick.exists(_ > loadedThrough))) {
      requestInput(Math.addExact(loadedThrough, 1L))
    } else if (nextTick.isEmpty || nextTick.exists(_ > horizon)) {
      truncated = next.nonEmpty
      require(truncated || ready.valuesIterator.forall(_.blocked == 0), "unresolved replies without future work")
      beginSynchronizationTiming()
      phase = Stopping
      pending = workers.toSet
      workers.foreach(_ ! StopConservativeRuntime(round, truncated, Option.when(truncated)(horizon)))
    } else if (changes.next.exists(t => next.forall(_.tick >= t))) {
      val (id, tick) = changes.pop()
      localTickOffset = tick
      lastChangeTick = Some(tick)
      changing = Some(id -> tick)
      phase = Changing
      simulationMetrics.currentTick.set(tick.toDouble)
      changeOwner.foreach((run, ref) => ref ! core.change.ChangeWire.Execute(run, id, tick))
    } else {
      val order = next.get
      val initialize = directInteractions && !directInitialized && ready.valuesIterator.exists(_.queuedTick.contains(order.tick))
      directInitialized = true
      val stage = order.tick -> (if (directInteractions) round else order.microstep)
      require(lastStage.forall(s => Ordering.Tuple2[Long, Long].lt(s, stage)), s"conservative frontier regression: $lastStage -> $stage")
      lastStage = Some(stage)
      localTickOffset = order.tick
      // Causal microsteps share one simulation tick; counting each batch inflates tick rates.
      if (!lastMetricTick.contains(order.tick)) {
        simulationMetrics.simulationTicks.inc()
        simulationMetrics.currentTick.set(order.tick.toDouble)
        if (duration > 0)
          simulationMetrics.simulationProgress.set(math.max(0.0, math.min(1.0,
            (order.tick - initialTick).toDouble / duration.toDouble)))
        val now = System.nanoTime()
        if (lastTickBroadcastNanos > 0)
          simulationMetrics.tickDuration.observe((now - lastTickBroadcastNanos) / 1e9)
        lastTickBroadcastNanos = now
        lastMetricTick = Some(order.tick)
      }
      phase = Executing
      pending = workers.toSet
      workers.foreach(_ ! ExecuteConservativeBatch(round, order.tick, if (directInteractions) 0L else order.microstep, initialize))
    }
  }

  private def freezeMigration(): Unit = {
    val request = pendingMigration.get
    pendingMigration = None
    val id = request.requestId
    beginRebalanceTiming()
    beginSynchronizationTiming()
    migrationFreezeNanos = System.nanoTime()
    migration = Some(id -> request)
    migrationMembers.clear()
    phase = FreezingMigration
    pending = workers.toSet
    workers.foreach(_ ! FreezeConservativeMigration(epoch, id, request.targetNodes, round))
    logInfo(s"[MIGRATION-FREEZE] request=$id round=$round tick=$localTickOffset shards=${request.shardIds.size}")
  }

  private def resumeMigration(): Unit = {
    beginSynchronizationTiming()
    migrationResumeNanos = System.nanoTime()
    phase = ResumingMigration
    pending = workers.toSet
    workers.foreach(_ ! ResumeConservativeMigration(epoch, migration.get._1))
  }

  override protected def pauseSimulation(): Unit = { isPaused = true; if (phase == Collecting) { finishSynchronizationTiming(failed = true); phase = Paused } }
  override protected def resumeSimulation(): Unit = { isPaused = false; if (phase == Paused) collect() }
  override protected def stopSimulation(): Unit = fail(new IllegalStateException("simulation cancelled externally"))
  protected def registerActor(event: org.htc.protobuf.core.entity.event.control.execution.RegisterActorEvent): Unit = ()
  protected def scheduleEvent(event: ScheduleEvent): Unit = throw new IllegalStateException("unowned conservative schedule")
  protected def finishEvent(event: FinishEvent): Unit = ()
  protected def sendSpontaneousEvent(tick: Tick, identity: Identify): Unit = ()
  protected def advanceToNextTick(): Unit = ()
  protected def nextTick: Option[Tick] = None
}
