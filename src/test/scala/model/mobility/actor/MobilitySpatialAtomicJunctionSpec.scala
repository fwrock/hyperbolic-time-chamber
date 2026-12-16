package org.interscity.htc.model.mobility.actor

import org.apache.pekko.actor.{Actor, Props}
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.interscity.htc.model.mobility.entity.state.NodeState
import org.interscity.htc.model.mobility.entity.state.enumeration.{LinkCapacityStateEnum, SimulationModeEnum}
import org.interscity.htc.model.mobility.entity.state.model.*
import org.interscity.htc.model.mobility.entity.event.data.link.{LinkCapacityFreedData, RegisterLinkCapacityData}
import org.interscity.htc.model.mobility.entity.event.node.LinkAccessData
import org.interscity.htc.model.mobility.entity.event.data.vehicle.{CancelLinkAccessRequestData, RequestLinkAccessData}
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import scala.collection.mutable

class MobilitySpatialAtomicJunctionSpec extends SpatialAtomicJunctionContract("mobility") {
  protected def make(walker: Boolean, micro: Boolean): SpatialAtomicJunctionRig = {
    val probe = TestProbe()
    val messages = mutable.ArrayBuffer.empty[(Long, AnyRef)]
    class Junction extends Node(Properties(entityId = "20", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      override protected def spatialTopology(config: SpatialLinkConfig): SpatialTopology = topology
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        messages += ((currentTick, data))
      override protected def report(data: Any, label: String): Unit = ()
      override protected def scheduleEvent(tick: Tick, resyncAfterRollback: Boolean): Unit = ()
      def init(): Unit = {
        state = NodeState(0, latitude = 0, longitude = 0, links = List(2, 700),
          junctionMovements = List(JunctionMovement(1, 2, 700)),
          simulationMode = Some(if (micro) SimulationModeEnum.MICRO else SimulationModeEnum.MESO),
          spatial = Some(SpatialLinkState(spatialConfig)))
        validateRuntimeCapabilities()
        input(RegisterLinkCapacityData(700, 1, state.simulationMode, atomicTransfer = true,
          junctionPath = Vector(Point2(0, 1.5), Point2(10, 1.5))), false)
      }
      def input(data: AnyRef, person: Boolean): Unit = {
        val classType = if (person) "mobility.actor.Person" else "mobility.actor.Car"
        actInteractWith(ActorInteractionEvent(currentTick, currentTick, if (person) 100 else 200,
          classType, "", classType, data = data, resourceId = "test", seq = 7))
      }
      def wake(tick: Long): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def data: NodeState = state
      def seed(points: Vector[Point2], speed: Double): Unit = {
        val entity = SpatialEntityRef(StringUtil.getModelClassName("mobility.actor.Person"), 100)
        val route = SpatialWalkRoute(1, Vector(Point2(-2.5, points.head.y), Point2(-0.5, points.head.y)), speed,
          Vector(SpatialWalkSection(SpatialDomainRef(SpatialDomainKind.Node, 20), points),
            SpatialWalkSection(SpatialDomainRef(SpatialDomainKind.Link, 2), Vector(Point2(10.5, points.last.y), Point2(12.5, points.last.y)))))
        val begin = BeginSpatialWalk(1, 10, 30, route, sectionIndex = 1)
        require(SpatialWalkGeometry.valid(topology, begin, entity))
        val placement = SpatialPlacement(entity, PedestrianFootprint(Pose2(points.head)))
        val spatial = state.spatial.get.copy(snapshot = SpatialSnapshot(tick = currentTick, placements = Vector(placement)),
          records = Vector(SpatialWalkRecord(entity, 1, "mobility.actor.Person", Some(begin), SpatialWalkStatus.Started,
            Some(placement), admittedTick = currentTick)))
        state = state.copy(spatial = Some(spatial))
        validateRuntimeCapabilities()
      }
      def restore(): Unit = applyMigrationSnapshot(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(buildMigrationSnapshot())))
    }
    val parent = TestActorRef[Actor](Props.empty)
    val node = TestActorRef[Junction](Props(new Junction), parent, "20").underlyingActor
    node.init()
    if (walker) node.seed(Vector(Point2(0.5, 1.5), Point2(9.5, 4.5)), 1)
    new SpatialAtomicJunctionRig {
      def request(): Unit = node.input(RequestLinkAccessData(2, approachLinkId = 1), false)
      def cancelRequest(): Unit = node.input(CancelLinkAccessRequestData(2), false)
      def cancelWalker(): Unit = node.input(CancelSpatialWalk(1), true)
      def sidewalkWalker(): Unit = node.seed(Vector(Point2(0.5, 4.5), Point2(4.5, 4.5), Point2(4.5, 0.5), Point2(9.5, 0.5)), 4)
      def release(): Unit = node.input(LinkCapacityFreedData(700, 1), false)
      def step(tick: Long): Unit = node.wake(tick)
      def restore(): Unit = node.restore()
      def pending: Int = node.data.capacityWaitQueue.valuesIterator.map(_.size).sum
      def reserved: Int = node.data.occupiedConnectors.getOrElse(700, 0)
      def grants: Vector[Long] = messages.collect { case (tick, d: LinkAccessData) if d.capacityState == LinkCapacityStateEnum.Available => tick }.toVector
      def sequences: Vector[Long] = messages.collect { case (_, d: LinkAccessData) => d.requestSeq }.toVector
      def point: Point2 = node.data.spatial.get.records.head.placement.get.footprint.pose.position
      def waitForExitCapacity(): Unit = {
        node.input(RegisterLinkCapacityData(2, 0, node.data.simulationMode), false)
        node.input(RequestLinkAccessData(2, approachLinkId = 700), false)
        pending shouldBe 1
        node.input(LinkCapacityFreedData(2, 1), false)
      }
      def validateUnsupported(): Unit = {
        intercept[IllegalArgumentException](node.data.copy(junctionMovements = Nil))
        intercept[IllegalArgumentException](node.data.copy(simulationMode = Some(SimulationModeEnum.MESO)))
        intercept[IllegalArgumentException](node.input(RegisterLinkCapacityData(700, 1, node.data.simulationMode), false))
        intercept[IllegalArgumentException](node.input(RegisterLinkCapacityData(700, 2, node.data.simulationMode, atomicTransfer = true), false))
      }
    }
  }
}
