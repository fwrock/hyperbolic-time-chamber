package org.interscity.htc
package model.mobility.micro.strategy

import core.types.Tick
import model.mobility.entity.state.model.{LaneConnectionIndex, VehicleInLane}
import model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum
import model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum.Red
import model.mobility.micro.model.{ CarFollowingModel, KraussModel }

import scala.collection.mutable

/** Default microscopic simulation strategy using a simplified Krauss-based car-following model.
  *
  * This implementation processes each lane independently, updating vehicle positions and velocities
  * based on gap to leader, speed limits, and safety constraints. Vehicles that reach the end of the
  * link or are stopped accumulate waiting time.
  *
  * Key features:
  *   - Car-following with safe velocity calculation based on gap and leader speed
  *   - Position clamping to prevent vehicles from exceeding link length
  *   - Waiting time tracking for stopped/congested vehicles
  *   - Lane-wise processing with front-to-back ordering
  *
  * @param carFollowingModel
  *   The car-following model to use (default: KraussModel)
  */
class DefaultMicroSimulationStrategy(
  private val carFollowingModel: CarFollowingModel = KraussModel()
) extends MicroSimulationStrategy {
  import DefaultMicroSimulationStrategy.SignalBlockerId

  private var initialized = false
  private var cachedLinkLength: Double = 0.0
  private var cachedSpeedLimit: Double = 0.0
  private var cachedLanes: Int = 0
  private var cachedMicroTimeStep: Double = 0.0

  override def initialize(
    linkLength: Double,
    speedLimit: Double,
    lanes: Int,
    microTimeStep: Double
  ): Unit = {
    this.cachedLinkLength = linkLength
    this.cachedSpeedLimit = speedLimit
    this.cachedLanes = lanes
    this.cachedMicroTimeStep = microTimeStep
    this.initialized = true
  }

  override def executeSubTick(
    vehiclesByLane: mutable.Map[Int, mutable.Queue[VehicleInLane]],
    subTick: Int,
    tick: Tick,
    linkLength: Double,
    speedLimit: Double,
    microTimeStep: Double,
    microTicksPerGlobalTick: Int,
    vehicleWaitingSeconds: mutable.Map[Long, Double],
    signalAtExit: Option[TrafficSignalPhaseStateEnum] = None,
    downstreamLeaders: Map[Long, VehicleInLane] = Map.empty,
    stopLineGapM: Double = 0.0,
    retainExits: Boolean = false,
    laneChanging: model.mobility.entity.state.model.LaneChangingConfig = model.mobility.entity.state.model.LaneChangingConfig(),
    laneConnections: List[model.mobility.entity.state.model.LaneConnection] = Nil,
    laneRestrictions: Map[Int,String] = Map.empty,
    movementSignals: Map[(Long,Int),TrafficSignalPhaseStateEnum] = Map.empty,
    laneChangedFn: (Long,Int,Int,String) => Unit = (_,_,_,_) => (),
    observedFn: (VehicleInLane,VehicleInLane,Int,Double) => Unit = (_,_,_,_) => (),
    downstreamLaneLeader: (Long,Int,Long) => Option[VehicleInLane] = (_,_,_) => None,
    disruptions: List[org.interscity.htc.model.disruption.RoadDisruption] = Nil,
    emergencyFn: (Long, Double) => Unit = (_, _) => ()
  ): Seq[MicroVehicleUpdate] = {
    val lastUpdateByVehicle = mutable.LinkedHashMap[Long, MicroVehicleUpdate]()
    val nSubTicks = math.max(1, microTicksPerGlobalTick)
    val laneIndex = LaneConnectionIndex(laneConnections)

    for (st <- 0 until nSubTicks) {
      val physicalStart = (tick-1).toDouble * microTimeStep * nSubTicks + st * microTimeStep
      val view = new org.interscity.htc.model.disruption.MicroDisruptionView(disruptions, vehiclesByLane.size,
        linkLength, (tick-1).toDouble + st.toDouble/nSubTicks)
      val avoided = DisruptionLaneChanges.execute(vehiclesByLane, view, laneChanging, laneRestrictions,
        laneIndex, speedLimit/3.6, microTimeStep, physicalStart, tick, downstreamLaneLeader, laneChangedFn)
      def accessible(lane: Int, v: VehicleInLane): Boolean = !avoided.contains(v.actorId) &&
        !view.overlapping(lane, v.position, v.rearPosition) &&
        !view.blockedAhead(lane, v.position, v.rearPosition, laneChanging.strategicLookaheadMeters)
      val strategicYieldLeaders = laneChanging.model match {
        case model.mobility.entity.state.model.LaneChangingModel.Mobil =>
          MobilLaneChangeStrategy.execute(vehiclesByLane,laneChanging,laneConnections,laneRestrictions,
            linkLength,speedLimit/3.6,microTimeStep,physicalStart,tick,laneChangedFn,downstreamLaneLeader,Some(laneIndex), accessible)
        case model.mobility.entity.state.model.LaneChangingModel.Lc2013 =>
          Lc2013LaneChangeStrategy.execute(vehiclesByLane,laneChanging,laneConnections,laneRestrictions,
            linkLength,speedLimit/3.6,microTimeStep,physicalStart,tick,laneChangedFn,downstreamLaneLeader,Some(laneIndex), accessible)
        case _ => Map.empty[Long,VehicleInLane]
      }
      vehiclesByLane.toVector.sortBy(_._1).foreach {
        case (laneId, vehicles) =>
          if (vehicles.nonEmpty) {
            val laneUpdates = processMicroLane(
              laneId = laneId,
              disruptionView = view,
              emergencyFn = emergencyFn,
              vehicles = vehicles,
              subTick = st,
              tick = tick,
              linkLength = linkLength,
              speedLimit = speedLimit,
              microTimeStep = microTimeStep,
              microTicksPerGlobalTick = nSubTicks,
              vehicleWaitingSeconds = vehicleWaitingSeconds,
              signalAtExit = signalAtExit,
              downstreamLeaders = downstreamLeaders,
              stopLineGapM = stopLineGapM,
              retainExits = retainExits,
              movementSignals = movementSignals,
              laneConnections = laneConnections,
              laneIndex = Some(laneIndex),
              strategicYieldLeaders = strategicYieldLeaders,
              strategicYieldGapM = laneChanging.minGapMeters,
              observedFn = (before,after,lane) => observedFn(before,after,lane,physicalStart)
            )
            laneUpdates.foreach(
              u => lastUpdateByVehicle.put(u.vehicleId, u)
            )
            val departed = laneUpdates.iterator.filter(_.reachedEnd).map(_.vehicleId).toSet
            if (departed.nonEmpty && !retainExits) vehicles.filterInPlace(v => !departed.contains(v.actorId))
          }
      }

    }
    lastUpdateByVehicle.values.toSeq
  }

  /** Processes a single lane during a sub-tick, updating all vehicles in order.
    *
    * For each vehicle:
    *   1. Identifies leader vehicle and calculates gap 2. Computes target velocity based on leader
    *      and safety constraints 3. Updates velocity with damped acceleration 4. Updates position
    *      (clamped to link length) 5. Tracks waiting time if vehicle is stopped 6. Generates update
    *      message for the vehicle actor
    *
    * @param laneId
    *   Lane identifier
    * @param vehicles
    *   Queue of vehicles in this lane (front to back)
    * @param subTick
    *   Current sub-tick index
    * @param tick
    *   Current global tick
    * @param linkLength
    *   Link length in meters
    * @param speedLimit
    *   Speed limit in km/h
    * @param microTimeStep
    *   Sub-tick duration in seconds
    * @param microTicksPerGlobalTick
    *   Number of sub-ticks per global tick
    * @param vehicleWaitingSeconds
    *   Mutable map tracking waiting time
    * @return
    *   Sequence of vehicle updates to broadcast
    */
  private def processMicroLane(
    laneId: Int,
    vehicles: mutable.Queue[VehicleInLane],
    subTick: Int,
    tick: Tick,
    linkLength: Double,
    speedLimit: Double,
    microTimeStep: Double,
    microTicksPerGlobalTick: Int,
    vehicleWaitingSeconds: mutable.Map[Long, Double],
    signalAtExit: Option[TrafficSignalPhaseStateEnum] = None,
    downstreamLeaders: Map[Long, VehicleInLane] = Map.empty,
    stopLineGapM: Double = 0.0,
    retainExits: Boolean = false,
    movementSignals: Map[(Long,Int),TrafficSignalPhaseStateEnum] = Map.empty,
    laneConnections: List[model.mobility.entity.state.model.LaneConnection] = Nil,
    laneIndex: Option[LaneConnectionIndex] = None,
    strategicYieldLeaders: Map[Long,VehicleInLane] = Map.empty,
    strategicYieldGapM: Double = 2.0,
    observedFn: (VehicleInLane,VehicleInLane,Int) => Unit = (_,_,_) => (),
    disruptionView: org.interscity.htc.model.disruption.MicroDisruptionView,
    emergencyFn: (Long, Double) => Unit
  ): Seq[MicroVehicleUpdate] = {
    VehicleInLane.sortFrontToBack(vehicles)
    val connectionIndex = laneIndex.getOrElse(LaneConnectionIndex(laneConnections))

    val updates = mutable.ArrayBuffer[MicroVehicleUpdate]()
    val previous = vehicles.toVector

    def safeBehind(vehicle: VehicleInLane, leader: VehicleInLane): Double =
      carFollowingModel.calculateSafeVelocity(
        currentVelocity = vehicle.velocity,
        desiredVelocity = vehicle.desiredSpeed(speedLimit / 3.6),
        gap = math.max(0.1, vehicle.gapTo(leader)),
        leaderVelocity = leader.velocity,
        maxAcceleration = vehicle.maxAcceleration,
        maxDeceleration = vehicle.maxDeceleration,
        minGap = vehicle.minGap,
        reactionTime = vehicle.reactionTime,
        deltaT = microTimeStep
      )

    for (i <- vehicles.indices) {
      val vehicle = previous(i)
      if (vehicle.pendingExitTick.nonEmpty) {
        vehicleWaitingSeconds.update(vehicle.actorId,
          vehicleWaitingSeconds.getOrElse(vehicle.actorId, 0.0) + microTimeStep)
      } else if (vehicle.entryTick < tick) {
        val endPosition = vehicle.arrivalPosition.getOrElse(linkLength)
        val aspect = movementSignals.get((vehicle.nextLinkId,laneId))
          .orElse(movementSignals.get((vehicle.nextLinkId,-1))).orElse(signalAtExit)
        val yellowStop = aspect.contains(model.mobility.entity.state.enumeration.TrafficSignalPhaseStateEnum.Yellow) &&
          vehicle.velocity * vehicle.velocity / (2 * vehicle.maxDeceleration) <= math.max(0,linkLength-stopLineGapM-vehicle.position)
        val legalLanes = connectionIndex.legal(vehicle.nextLinkId)
        val wrongLane = legalLanes.nonEmpty && !legalLanes.contains(laneId)
        val blocked = endPosition == linkLength && (aspect.contains(Red) || yellowStop || wrongLane)
        val applicableSignal = Option.when(blocked)(VehicleInLane(SignalBlockerId,"",linkLength-stopLineGapM+vehicle.minGap,
          0,0,0,maxAcceleration=0,maxDeceleration=0))
        val originalLeader = if (i > 0) Some(previous(i - 1))
          // A nearer moving vehicle must not hide the stricter stopped signal constraint.
          else (applicableSignal.toList ++ downstreamLeaders.get(vehicle.actorId))
            .minByOption(v => (safeBehind(vehicle, v), v.rearPosition, v.actorId))

        val hazard = DisruptionLaneChanges.obstacle(disruptionView, laneId, vehicle)
        val leader = (originalLeader.toList ++ hazard).minByOption(v => (safeBehind(vehicle,v), v.rearPosition, v.actorId))
        val (rawGap, leaderVel) = leader match {
          case Some(l) =>
            (vehicle.gapTo(l), l.velocity)
          case None =>
            (linkLength - vehicle.position, speedLimit / 3.6)
        }
        val gap = math.max(0.1, rawGap)

        val maxAcceleration = vehicle.maxAcceleration
        val maxDeceleration = vehicle.maxDeceleration
        val yieldSafe = strategicYieldLeaders.get(vehicle.actorId).fold(Double.PositiveInfinity) { neighbour =>
          // A side-by-side car must create longitudinal room, not merely match its neighbour's
          // speed. Braking remains bounded below; no position or velocity is reset here.
          if (vehicle.gapTo(neighbour) < strategicYieldGapM) 0.0 else safeBehind(vehicle,neighbour)
        }
        val desiredSpeed = vehicle.desiredSpeed(speedLimit / 3.6)
        val rawSafe = math.min(desiredSpeed, math.min(leader.fold(desiredSpeed)(safeBehind(vehicle, _)),yieldSafe))
        val turnSafe = vehicle.exitSpeedLimitMps.map { roadTurnLimit =>
          val limit = vehicle.desiredSpeed(roadTurnLimit)
          val brakingStep = maxDeceleration * microTimeStep
          // Include this step's travel before the remaining braking distance to avoid late turn braking.
          math.max(limit, -brakingStep + math.sqrt(brakingStep * brakingStep + limit * limit +
            2.0 * maxDeceleration * math.max(0.0, linkLength - vehicle.position)))
        }.getOrElse(Double.PositiveInfinity)
        val zoneSafe = disruptionView.speedTarget(laneId, vehicle.position, vehicle.rearPosition,
          speedLimit/3.6, maxDeceleration, microTimeStep)
        val safeTargetVel = if (rawSafe.isNaN || rawSafe.isInfinite) 0.0 else math.min(rawSafe, math.min(turnSafe, zoneSafe))
        val velDiff = safeTargetVel - vehicle.velocity
        val velChange =
          if (velDiff >= 0)
            math.min(velDiff, maxAcceleration * microTimeStep)
          else
            math.max(velDiff, -maxDeceleration * microTimeStep)
        val rawNewVelocity = vehicle.velocity + velChange
        val deterministicVelocity = math.max(
          0.0,
          math.min(
            if (rawNewVelocity.isNaN || rawNewVelocity.isInfinite) 0.0 else rawNewVelocity,
            desiredSpeed
          )
        )
        val physicalStep = (tick-1)*microTicksPerGlobalTick + subTick
        val cappedVelocity = model.mobility.micro.model.DriverRandomness.velocity(
          vehicle,deterministicVelocity,physicalStep,microTimeStep)

        val rawNewPosition = vehicle.position + cappedVelocity * microTimeStep
        val boundaryPosition = if (math.abs(rawNewPosition - endPosition) < 1e-10) endPosition
          else math.min(rawNewPosition, endPosition)
        // A count-based admission stop can remove the leader's speed within one step.
        // Preserve geometric spacing even when bounded car-following deceleration cannot do so.
        val positionLimit = if (retainExits || disruptionView.hasObstacles) {
          val obstacles = if (i > 0) List(previous(i - 1))
            else applicableSignal.toList ++ downstreamLeaders.get(vehicle.actorId)
          obstacles.map(_.rearPosition - vehicle.minGap).minOption
            .fold(linkLength)(limit => math.max(vehicle.position, limit))
        } else linkLength
        val obstacleLimit = disruptionView.barrier(laneId, vehicle.position, vehicle.rearPosition)
          .map(at => math.max(vehicle.position, at - vehicle.minGap)).getOrElse(linkLength)
        val newPosition = math.min(boundaryPosition, math.min(positionLimit, obstacleLimit))

        val exitBlocked = blocked
        val reachedEnd = newPosition >= endPosition && !exitBlocked
        val actualVelocity = if (newPosition >= linkLength && exitBlocked) 0.0
          else if (newPosition + 1e-10 < boundaryPosition)
            math.max(0.0, (newPosition - vehicle.position) / microTimeStep)
          else cappedVelocity
        val emergency = (vehicle.velocity - actualVelocity) / microTimeStep
        if (disruptionView.hasObstacles && emergency > maxDeceleration + 1e-8) emergencyFn(vehicle.actorId, emergency)
        val newAcceleration = if (retainExits || vehicle.sigma > 0.0 || disruptionView.hasObstacles) (actualVelocity - vehicle.velocity) / microTimeStep
          else velChange / microTimeStep

        if (actualVelocity < 0.1) {
          vehicleWaitingSeconds.update(
            vehicle.actorId,
            vehicleWaitingSeconds.getOrElse(vehicle.actorId, 0.0) + microTimeStep
          )
        }

        vehicles(i) = vehicle.copy(
          position = newPosition,
          // Admission may outlive this tick. Keep its rear bumper visible until LeaveLink cleanup.
          velocity = if (retainExits && reachedEnd) 0.0 else actualVelocity,
          acceleration = if (retainExits && reachedEnd) 0.0 else newAcceleration,
          pendingExitTick = Option.when(retainExits && reachedEnd)(tick)
        )

        observedFn(vehicle,vehicles(i),laneId)
        if (reachedEnd || subTick >= microTicksPerGlobalTick - 1) {
          updates += MicroVehicleUpdate(
            vehicleId = vehicle.actorId,
            shardId = vehicle.shardId,
            subTick = subTick,
            position = newPosition,
            velocity = actualVelocity,
            acceleration = newAcceleration,
            currentLane = laneId,
            leaderVehicle = leader.map(_.actorId),
            gapToLeader = gap,
            leaderVelocity = leaderVel,
            safeVelocity = actualVelocity,
            reachedEnd = reachedEnd,
            remainingStepSeconds = if (reachedEnd && cappedVelocity > 0.0)
              math.max(0.0, math.min(microTimeStep, (rawNewPosition - endPosition) / cappedVelocity))
            else 0.0,
            distanceTraveled = Some(math.max(0.0, newPosition - vehicle.entryPosition))
          )
        }
      }
    }

    VehicleInLane.sortFrontToBack(vehicles)

    updates.toSeq
  }
}

object DefaultMicroSimulationStrategy {

  /** Sentinel `VehicleInLane.actorId` for the virtual signal-blocker leader placed at the link
    * exit on Red (see `processMicroLane`) -- never a real vehicle id, so kept out-of-band as a
    * named negative constant rather than a magic literal (real vehicle ids are non-negative,
    * generated by `IdUtil`/the load pipeline).
    */
  val SignalBlockerId: Long = -1L

  /** Creates a default micro simulation strategy with Krauss car-following model.
    */
  def apply(): DefaultMicroSimulationStrategy = new DefaultMicroSimulationStrategy()

  /** Creates a micro simulation strategy with a custom car-following model.
    *
    * @param carFollowingModel
    *   The car-following model to use
    */
  def apply(carFollowingModel: CarFollowingModel): DefaultMicroSimulationStrategy =
    new DefaultMicroSimulationStrategy(carFollowingModel)
}
