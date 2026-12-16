package org.interscity.htc.model.mobility.actor

import org.apache.pekko.actor.{Actor, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.{CreationTypeEnum, ReportTypeEnum}
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.mobility.entity.state.LinkState
import org.interscity.htc.model.mobility.entity.state.enumeration.{ActorTypeEnum, SimulationModeEnum}
import org.interscity.htc.model.mobility.entity.state.model.*
import org.interscity.htc.model.mobility.entity.event.data.*
import org.interscity.htc.model.mobility.entity.event.data.link.LinkInfoData
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import scala.collection.mutable

class MobilitySharedSpatialRoadSpec extends SharedSpatialRoadContract("mobility") {
  protected def make(micro: Boolean, substeps: Int): SharedSpatialRoadRig = {
    val probe = TestProbe()
    val messages = mutable.ArrayBuffer.empty[(Long, Long, AnyRef)]
    class Road extends Link(Properties(entityId = "1", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      var next: Option[Long] = None
      override protected def spatialTopology(config: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        messages += ((currentTick, id, data))
      override protected def report(data: Any, label: String): Unit = ()
      override protected def reportToSpecificReporter(reporterType: ReportTypeEnum, data: Any, label: String): Unit = ()
      override protected def scheduleEvent(tick: Tick, resyncAfterRollback: Boolean): Unit = next = Some(tick)
      override protected def onFinishSpontaneous(tick: Option[Tick], destruct: Boolean): Unit = {
        next = tick
        super.onFinishSpontaneous(tick, destruct)
      }
      def init(): Unit = {
        state = LinkState(0, from = 10, to = 20, length = 40, lanes = 1, speedLimit = 72, capacity = 100, freeSpeed = 72,
          simulationMode = if (micro) SimulationModeEnum.MICRO else SimulationModeEnum.MESO,
          microTimeStep = 1.0 / substeps, microTicksPerGlobalTick = substeps,
          microEntry = MicroEntryConfig(enabled = micro),
          mesoCapacity = Option.unless(micro)(MesoCapacityConfig(3600, 10)),
          spatial = Some(SpatialLinkState(spatialConfig)))
        validateRuntimeCapabilities()
      }
      def data: LinkState = state
      def wake(tick: Long): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def input(data: AnyRef, person: Boolean): Unit = {
        val classType = if (person) "mobility.actor.Person" else "mobility.actor.Car"
        actInteractWith(ActorInteractionEvent(currentTick, currentTick, if (person) 100 else 200,
          classType, "", classType, data = data, resourceId = "test", seq = 7))
      }
      def restore(): Unit = {
        val saved = JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot()))
        applyMigrationSnapshot(saved)
      }
    }
    val parent = TestActorRef[Actor](Props.empty)
    val road = TestActorRef[Road](Props(new Road), parent, "1").underlyingActor
    road.init()
    new SharedSpatialRoadRig {
      private var autoLeave = true
      def holdAtExit(): Unit = autoLeave = false
      def walk(points: Vector[Point2], speed: Double): Unit =
        road.input(BeginSpatialWalk(1, 10, 20, SpatialWalkRoute(1, points, speed)), person = true)
      def enter(front: Double, speed: Double): Unit = road.input(EnterLinkData(ActorTypeEnum.Car,
        CreationTypeEnum.LoadBalancedDistributed, 4.5, initialPosition = front, initialVelocity = speed), person = false)
      def cancel(): Unit = road.input(CancelSpatialWalk(1), person = true)
      def leave(): Unit = road.input(LeaveLinkData(ActorTypeEnum.Car, 4.5, CreationTypeEnum.LoadBalancedDistributed), person = false)
      def step(tick: Long): Unit = {
        val old = exits
        road.wake(tick)
        if (autoLeave && exits > old) leave()
      }
      def restore(): Unit = road.restore()
      def spatial: SpatialLinkState = road.data.spatial.get
      def positions: Vector[Double] = road.data.vehiclesByLane.valuesIterator.flatten.map(_.position).toVector
      def pending: Int = if (micro) road.data.pendingMicroEntries.size else road.data.mesoCapacityState.entries.size
      def registered: Int = road.data.registered.size
      def admissions: Vector[Long] = messages.collect {
        case (tick, 200L, _: MicroEnterLinkData) => tick
        case (tick, 200L, _: LinkInfoData) if !micro => tick
      }.toVector
      def exits: Int = messages.count(_._3.isInstanceOf[MicroLeaveLinkData])
      def next: Option[Long] = road.next
      def validateUnsupported(): Unit = {
        intercept[IllegalArgumentException](road.data.copy(lanes = 2))
        intercept[IllegalArgumentException](road.data.copy(microEntry = MicroEntryConfig()))
        intercept[IllegalArgumentException](road.data.copy(carryMicroRemainder = true))
        intercept[IllegalArgumentException](road.data.copy(microTimeStep = 0.02))
        intercept[IllegalArgumentException] {
          road.input(EnterLinkData(ActorTypeEnum.Car, CreationTypeEnum.LoadBalancedDistributed, 4.5,
            minGap = Some(0.1)), person = false)
        }
      }
    }
  }
}
