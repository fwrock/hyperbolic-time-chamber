package org.interscity.htc.model.civil

import org.interscity.htc.core.actor.manager.loadbalance.migration.MigrationSnapshot
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ ActorInteractionEvent, FinishEvent, SpontaneousEvent }
import org.interscity.htc.model.civil.entity.event.CivilNeighborhoodObserved
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.types.Tick
import org.interscity.htc.model.mobility.entity.state.{ PersonState, TripExecutionState }
import org.interscity.htc.model.mobility.entity.state.plan.*
import org.interscity.htc.model.civil.coupling.mobility.mobility.Civilian
import org.interscity.htc.model.civil.entity.state.*
import org.apache.pekko.testkit.{ TestActorRef, TestProbe }
import scala.collection.mutable
import scala.concurrent.duration.*

class MobilityCivilianSpec extends CivilianLifecycleContract("mobility") {
  protected def make(civilConfig: CivilConfig, terminal: Boolean, unreachable: Set[(Long, Long)]): CivilTestRig = {
    val probe = TestProbe()
    class TestCivilian(properties: Properties) extends Civilian(properties) {
      var next: Option[Long] = None
      var destroyed = false
      var reports: List[(String, Map[String, Any])] = Nil
      val edges = Map((1L, 2L) -> (11L, 14.0), (2L, 1L) -> (12L, 28.0),
        (1L, 3L) -> (13L, 42.0), (2L, 3L) -> (14L, 56.0), (3L, 2L) -> (15L, 56.0))
      override protected lazy val walkingHandler = new org.interscity.htc.model.mobility.support.person.PersonWalkingTripHandler(
        getEntityId, (data, label) => report(data, label), _ => (), _ => (),
        id => edges.values.find(_._1 == id).map(_._2),
        (origin, destination) => if (unreachable.contains((origin, destination))) None
          else edges.get((origin, destination)).map { case (id, length) =>
            (length, mutable.Queue((id, destination)))
          })
      override protected def sendMessageTo(entityId: Long, shardId: String, data: AnyRef,
        eventType: String, actorType: CreationTypeEnum): Unit = ()
      override protected def report(data: Any, label: String): Unit = data match {
        case m: Map[?, ?] => reports = reports :+ (label, m.asInstanceOf[Map[String, Any]])
        case _ => ()
      }
      override protected def onFinishSpontaneous(scheduleTick: Option[Tick], destruct: Boolean): Unit = {
        next = scheduleTick
        destroyed = destruct
        super.onFinishSpontaneous(scheduleTick, destruct)
      }
      def init(): Unit = {
        val plan = if (terminal) List(Activity("home", 1L, AtTick(5L)))
          else List(Activity("home", 1L, AtTick(1000L)), WalkLeg(1L, 3L, Some(List((13L, 3L)))),
            Activity("work", 3L, AtTick(2000L)))
        state = PersonState(originalPlan = plan, civil = Some(CivilState(civilConfig)), scheduleAlreadyTruncated = true)
        onFinishInitialize()
      }
      def data: PersonState = state
      def wake(tick: Long): Unit = { currentTick = tick; actSpontaneous(SpontaneousEvent(tick, probe.ref)) }
      def reply(id: Long, observation: CivilNeighborhoodObservation, senderId: Long): Unit = {
        currentTick = math.max(currentTick, observation.tick)
        actInteractWith(ActorInteractionEvent(observation.tick, observation.tick, senderId,
          CivilActorClasses.Environment, "environment", CivilActorClasses.Environment,
          data = CivilNeighborhoodObserved(id, 0L, observation), resourceId = "test"))
      }
      def checkpoint: MigrationSnapshot = buildMigrationSnapshot()
      def restore(snapshot: MigrationSnapshot): Unit = applyMigrationSnapshot(snapshot)
    }
    val ref = TestActorRef(new TestCivilian(Properties(entityId = "1", resourceId = "test",
      creatorManager = probe.ref, reporters = mutable.Map.empty, actorType = CreationTypeEnum.PoolDistributed)))
    val actor = ref.underlyingActor
    actor.init()
    new CivilTestRig {
      def wake(tick: Long): Unit = actor.wake(tick)
      def dispatch(tick: Long): FinishEvent = {
        ref ! SpontaneousEvent(tick, probe.ref)
        val result = probe.expectMsgType[FinishEvent](5.seconds)
        probe.expectNoMessage(30.millis)
        result
      }
      def civil: CivilState = actor.data.civil.get
      def next: Option[Long] = actor.next
      def destroyed: Boolean = actor.destroyed
      def node: Option[Long] = actor.data.currentPhysicalNodeId
      def traveling: Boolean = actor.data.tripExecution.isInstanceOf[TripExecutionState.Traveling]
      def distance: Double = actor.data.totalDistanceTraveled
      def completedTrips: Int = actor.data.completedTrips
      def completionReported: Boolean = actor.data.scheduleCompleteReported
      def reports: List[(String, Map[String, Any])] = actor.reports
      def reply(id: Long, observation: CivilNeighborhoodObservation, senderId: Long): Unit = actor.reply(id, observation, senderId)
      def checkpoint: MigrationSnapshot = actor.checkpoint
      def restore(snapshot: MigrationSnapshot): Unit = actor.restore(snapshot)
    }
  }
}
