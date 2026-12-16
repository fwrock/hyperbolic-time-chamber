package org.interscity.htc.model.mobility.actor

import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.mobility.entity.state.{LinkState, PersonState, TripExecutionState}
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.walking.*
import org.apache.pekko.testkit.{TestActorRef, TestProbe}
import org.htc.protobuf.core.entity.event.control.execution.DestructEvent
import scala.collection.mutable

class MobilityNativeSpatialWalkingSpec extends SpatialNativeWalkingContract("mobility") {
  "Physical link configuration" should "reject vehicular lanes, capacity and MICRO integration before execution" in {
    val initial = LinkState(0, from = 10, to = 20, length = 4, lanes = 0, speedLimit = 5, capacity = 0, freeSpeed = 5,
      spatial = Some(SpatialLinkState(spatialConfig)))
    an[IllegalArgumentException] should be thrownBy initial.copy(lanes = 1)
    an[IllegalArgumentException] should be thrownBy initial.copy(capacity = 10)
    an[IllegalArgumentException] should be thrownBy initial.copy(
      simulationMode = org.interscity.htc.model.mobility.entity.state.enumeration.SimulationModeEnum.MICRO)
  }

  protected def make(enabled: Boolean, physicalPlan: Boolean): SpatialNativeWalkingRig = {
    val probe = TestProbe()
    val outgoing = mutable.Queue.empty[(Boolean, Long, AnyRef, String)]
    class TestPerson extends Person(Properties(entityId = "100", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      var next: Option[Long] = None
      var finishes = 0
      override protected lazy val walkingHandler = new org.interscity.htc.model.mobility.support.person.PersonWalkingTripHandler(
        getEntityId, (_, _) => (), _ => (), _ => (), _ => Some(4.0), (_, _) => None)
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        outgoing.enqueue((true, currentTick, data, kind))
      override protected def report(data: Any, label: String): Unit = ()
      override protected def onFinishSpontaneous(nextTick: Option[Tick], destruct: Boolean): Unit = {
        next = nextTick; finishes += 1
        super.onFinishSpontaneous(nextTick, destruct)
      }
      def init(): Unit = {
        val plan = List(Activity("home", 10, AtTick(1)),
          WalkLeg(10, 20, Some(List(1L -> 20L)), Option.when(physicalPlan)(route)),
          Activity("work", 20, AtTick(100)))
        state = PersonState(originalPlan = plan, cursor = PlanCursor(Nil, RemainingQueue(plan)), scheduleAlreadyTruncated = true)
      }
      def data: PersonState = state
      def wake(tick: Long): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def receiveAt(tick: Long, data: AnyRef, kind: String, senderId: Long = 1): Unit = {
        currentTick = tick
        actInteractWith(ActorInteractionEvent(tick, tick, senderId, "mobility.actor.Link", "", "mobility.actor.Link",
          eventType = kind, data = data, resourceId = "test"))
      }
      def checkpoint: MigrationSnapshot = buildMigrationSnapshot()
      def restore(value: MigrationSnapshot): Unit = applyMigrationSnapshot(value)
      def cancel(): Unit = onDestruct(DestructEvent())
    }
    class TestLink extends Link(Properties(entityId = "1", resourceId = "test", creatorManager = probe.ref, reporters = mutable.Map.empty)) {
      var next: Option[Long] = None
      override protected def sendMessageTo(id: Long, shard: String, data: AnyRef, kind: String, creation: CreationTypeEnum): Unit =
        outgoing.enqueue((false, currentTick, data, kind))
      override protected def report(data: Any, label: String): Unit = ()
      override protected def scheduleEvent(tick: Tick, resyncAfterRollback: Boolean): Unit = next = Some(tick)
      override protected def onFinishSpontaneous(tick: Option[Tick], destruct: Boolean): Unit = {
        next = tick
        super.onFinishSpontaneous(tick, destruct)
      }
      override protected def spatialTopology(config: SpatialLinkConfig): SpatialTopology =
        SpatialTopologyResources.select(PreparedSpatialTopology("walkway", spatialConfig.topologySha256, topology), config)
      def init(): Unit = {
        state = LinkState(0, from = 10, to = 20, length = 4, lanes = 0, speedLimit = 5, capacity = 0, freeSpeed = 5,
          spatial = Option.when(enabled)(SpatialLinkState(spatialConfig)))
        validateRuntimeCapabilities()
      }
      def data: LinkState = state
      def wake(tick: Long): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def receiveAt(tick: Long, data: AnyRef, kind: String): Unit = {
        currentTick = tick
        actInteractWith(ActorInteractionEvent(tick, tick, 100, "mobility.actor.Person", "", "mobility.actor.Person",
          eventType = kind, data = data, resourceId = "test"))
      }
      def checkpoint: MigrationSnapshot = buildMigrationSnapshot()
      def restore(value: MigrationSnapshot): Unit = applyMigrationSnapshot(value)
    }
    val parent = TestActorRef[org.apache.pekko.actor.Actor](org.apache.pekko.actor.Props.empty)
    val person = TestActorRef[TestPerson](org.apache.pekko.actor.Props(new TestPerson), parent, "100").underlyingActor
    val link = TestActorRef[TestLink](org.apache.pekko.actor.Props(new TestLink), parent, "1").underlyingActor
    person.init(); link.init()
    new SpatialNativeWalkingRig {
      def wakePerson(tick: Long): Unit = person.wake(tick)
      def wakeLink(tick: Long): Unit = link.wake(tick)
      def deliver(): Unit = {
        var delivered = 0
        while (outgoing.nonEmpty && delivered < 100) {
          val (fromPerson, tick, data, kind) = outgoing.dequeue()
          if (fromPerson) link.receiveAt(tick, data, kind) else person.receiveAt(tick, data, kind)
          delivered += 1
        }
        require(delivered < 100, "physical walking produced a reply cycle")
      }
      def cancel(): Unit = person.cancel()
      def badCompletion(): Unit = {
        val walk = physical.get
        val update = SpatialWalkUpdate(walk.generation, walk.placement.get, 4, true, 3)
        person.receiveAt(3, update, SpatialWalkEventType.SpatialWalkUpdate.toString, senderId = 99)
        person.receiveAt(3, update.copy(generation = 99), SpatialWalkEventType.SpatialWalkUpdate.toString)
      }
      def pending: Int = outgoing.size
      def personNext: Option[Long] = person.next
      def linkNext: Option[Long] = link.next
      def personNode: Option[Long] = person.data.currentPhysicalNodeId
      def distance: Double = person.data.totalDistanceTraveled
      def completedTrips: Int = person.data.completedTrips
      def physical: Option[SpatialPersonWalk] = person.data.tripExecution match {
        case t: TripExecutionState.Traveling => t.spatialWalking
        case _ => None
      }
      def linkSpatial: Option[SpatialLinkState] = link.data.spatial
      def checkpoint: (MigrationSnapshot, MigrationSnapshot) = (person.checkpoint, link.checkpoint)
      def restore(value: (MigrationSnapshot, MigrationSnapshot)): Unit = {
        person.restore(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(value._1)))
        link.restore(JsonUtil.fromJson[MigrationSnapshot](JsonUtil.toJson(value._2)))
        outgoing.clear()
      }
      def finishes: Int = person.finishes
    }
  }
}
