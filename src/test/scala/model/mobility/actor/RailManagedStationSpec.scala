package org.interscity.htc.model.mobility.actor

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestActorRef
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.mobility.entity.state.{SubwayStationState, SubwayState}
import org.interscity.htc.model.mobility.entity.state.model.{SubwayInformation,SubwayLineInformation,SubwayRouteEntry,SubwayStationNode}
import org.interscity.htc.model.rail.entity.configuration.*
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.entity.event.data.*
import org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class RailManagedStationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("mobilityRailDispatch", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off\nhtc.shared-state.enabled=false").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val serviceKey = RailServiceKey("A", "outbound")
  private def state(garage: Boolean) = SubwayStationState(0, "garage", 1, true, garage,
    mutable.Map("A" -> SubwayLineInformation(10, firstDepartureTick = Some(10L))),
    mutable.Map("A" -> mutable.Queue.from(if (garage) List(201L,202L,203L).map(id => SubwayInformation("A", id, 200, 4, 10, 10)) else Nil)),
    mutable.Map("A" -> mutable.Queue(SubwayRouteEntry(SubwayStationNode(17,3),19))),
    railBinding = Some(RailStationBinding(10, List(RailStationService(serviceKey,10,garage)))))
  private def actor(id: String) = TestActorRef(new RailManagedStationProbe(Properties(entityId=id,
    reporters=mutable.Map.empty,timeManagers=mutable.Map.empty)),id).underlyingActor
  private def command(data: AnyRef) = ActorInteractionEvent(0,0,10,"mobility.actor.RailServiceManager","10",
    "mobility.actor.RailServiceManager",data=data,resourceId="test")

  "the mobility managed station" should "dispatch on the actual tick, restore capacity and retain initialization obligations in snapshots" in {
    val station = actor("1001")
    station.install(state(true))
    val change = RailServiceChange("repair",1001,serviceKey,15,40,Some(20L),Some(100),Some(2))
    station.actInteractWith(command(SetRailDispatchSchedule(RailDispatchSchedule(1,List(change)))))
    station.wakes.last shouldBe 10L
    station.at(10); station.actSpontaneous(SpontaneousEvent(10,null))
    station.births.size shouldBe 1
    station.snapshot.railDispatch.pendingBirths shouldBe Set(201L)
    JsonUtil.fromJson[SubwayState](station.births.head._2).startTick shouldBe 10L
    station.ack(201)
    station.at(15); station.actSpontaneous(SpontaneousEvent(15,null))
    station.births.size shouldBe 1
    station.finishes.last shouldBe Some(30L)
    station.at(30); station.actSpontaneous(SpontaneousEvent(30,null))
    JsonUtil.fromJson[SubwayState](station.births.last._2).capacity shouldBe 100
    station.install(JsonUtil.fromJson[SubwayStationState](JsonUtil.toJson(station.snapshot)))
    station.snapshot.railDispatch.pendingBirths shouldBe Set(202L)
    station.ack(202)
    station.at(40); station.actSpontaneous(SpontaneousEvent(40,null))
    station.births.map(b => JsonUtil.fromJson[SubwayState](b._2).startTick).toList shouldBe List(10L,30L,40L)
    JsonUtil.fromJson[SubwayState](station.births.last._2).capacity shouldBe 200
    station.ack(203)
    station.at(41); station.actSpontaneous(SpontaneousEvent(41,null))
    station.finishes.last shouldBe None
  }

  it should "apply scheduled maintenance even without a garage and preserve a separate protest closure" in {
    val station = actor("1002")
    station.install(state(false))
    val plan = SetRailStationSchedule(RailStationSchedule(1,List(RailStationClosure("repair",1002,20,30))))
    station.actInteractWith(command(plan))
    station.wakes.last shouldBe 20L
    station.at(20); station.actSpontaneous(SpontaneousEvent(20,null))
    station.snapshot.railControl.accessAllowed shouldBe false
    station.finishes.last shouldBe Some(30L)
    station.at(25)
    station.actInteractWith(command(SetStationRestriction(RailRestrictionCause.Protest,1,true)))
    station.at(30); station.actSpontaneous(SpontaneousEvent(30,null))
    station.snapshot.railControl.scheduledClosed shouldBe false
    station.snapshot.railControl.accessAllowed shouldBe false
    station.actInteractWith(command(SetStationRestriction(RailRestrictionCause.Protest,2,false)))
    station.snapshot.railControl.accessAllowed shouldBe true
  }
  it should "hold an unavailable composition in the garage and dispatch once at its release" in {
    val station = actor("1003")
    station.install(state(true))
    val hold = RailTechnicalHold("garage-repair",serviceKey,0,50,Some(201L),RailRestrictionCause.Maintenance)
    station.actInteractWith(command(SetRailDispatchSchedule(RailDispatchSchedule(1,holds=List(hold)))))
    station.at(10); station.actSpontaneous(SpontaneousEvent(10,null))
    station.births shouldBe empty
    station.finishes.last shouldBe Some(50L)
    station.at(50); station.actSpontaneous(SpontaneousEvent(50,null))
    station.births.size shouldBe 1
    JsonUtil.fromJson[SubwayState](station.births.head._2).startTick shouldBe 50L
    station.snapshot.railDispatch.lastDepartures(serviceKey.key) shouldBe 50L
  }

}
