package org.interscity.htc
package model.mobility.support.link

import core.entity.event.ActorInteractionEvent
import model.disruption.*
import model.mobility.entity.state.{LinkState, CarState}
import model.mobility.entity.state.enumeration.ActorTypeEnum
import model.mobility.entity.event.data.EnterLinkData
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class LinkDisruptionHandlerSpec extends AnyFlatSpec with Matchers {
  private class Fixture(events: List[RoadDisruption]) {
    var tick = 0L
    var state = LinkState.createMeso(startTick = 0, from = 1, to = 2, length = 100,
      lanes = 2, speedLimit = 36, capacity = 20, freeSpeed = 36).copy(disruptions = events)
    val sent = mutable.Buffer.empty[AnyRef]
    val wakes = mutable.Buffer.empty[Long]
    val handler = new LinkDisruptionHandler(() => state, () => tick, () => 10L,
      (_, _, d, _) => { sent += d; () }, t => { wakes += t; () }, (_, _) => ())
    def request(seq: Long = 7L) = ActorInteractionEvent(tick, 0, 501L, "mobility.actor.Car", "", "mobility.actor.Car",
      data = "unused", resourceId = "", seq = seq)
    val entry = EnterLinkData(ActorTypeEnum.Car, core.enumeration.CreationTypeEnum.LoadBalancedDistributed, 4.5)
  }
  "Link disruptions" should "deny admission before occupancy changes and correlate the reply" in {
    val f = new Fixture(List(RoadDisruption("flood", 10, 40, closeEntry = true)))
    f.handler.validate(); f.tick = 10
    f.handler.beforeEntry(f.request(), f.entry) shouldBe false
    f.state.registered.size shouldBe 0
    val denial = f.sent.head.asInstanceOf[DisruptionEntryDenied]
    denial.requestSeq shouldBe 7L
    denial.fromNode shouldBe 1L
    denial.observation.clearanceTick shouldBe None
    f.tick = 40
    f.handler.beforeEntry(f.request(), f.entry) shouldBe true
  }
  it should "return a reserved Node slot on denial but never manufacture a slot for initial admission" in {
    val f = new Fixture(List(RoadDisruption("closed", 0, 40, closeEntry = true)))
    f.handler.beforeEntry(f.request(), f.entry)
    f.sent.size shouldBe 1
    f.sent.clear()
    f.handler.beforeEntry(f.request(), f.entry.copy(nodeCapacityReserved = true))
    f.sent.collect { case d: model.mobility.entity.event.data.link.LinkCapacityFreedData => d.freedCount }.toList shouldBe List(1)
    f.state.registered.size shouldBe 0
  }
  it should "publish clearance only when every active event announces it" in {
    val f = new Fixture(List(RoadDisruption("a", 0, 40, closeEntry = true, announceClearance = true)))
    f.handler.beforeEntry(f.request(), f.entry)
    f.sent.head.asInstanceOf[DisruptionEntryDenied].observation.clearanceTick shouldBe Some(40L)
  }
  it should "preserve admitted progress and answer old completion wakes after checkpoint restoration" in {
    val f = new Fixture(List(RoadDisruption("flood", 30, 60, speedFactor = 0.5)))
    f.state.disruptedTraversals = List(MesoDisruptedTraversal(501, "mobility.actor.Car", 0, 100))
    f.state = JsonUtil.fromJson[LinkState](JsonUtil.toJson(f.state))
    f.state.disruptions.head.cause shouldBe DisruptionCause.Other
    f.tick = 100; f.handler.check(f.request())
    f.sent.last shouldBe DisruptedTraversalStatus(7, false, Some(115L))
    f.tick = 115; f.handler.check(f.request())
    f.sent.last shouldBe DisruptedTraversalStatus(7, true, None)
  }
  it should "keep disruption state on vehicle JSON checkpoints" in {
    val car = CarState(startTick = 0, origin = 1, destination = 2, actorType = ActorTypeEnum.Car, size = 4.5)
    car.disruptionTimingTick = 42L
    car.disruptionControlled = true
    car.disruptionDecisionPending = true
    car.disruptionAvoidLinks = Set(10L)
    car.disruptionObservations = List(DisruptionObservation(10, 5, false, 0, List("flood")))
    val restored = JsonUtil.fromJson[CarState](JsonUtil.toJson(car))
    restored.disruptionTimingTick shouldBe 42L
    restored.disruptionControlled shouldBe true
    restored.disruptionDecisionPending shouldBe true
    restored.disruptionAvoidLinks shouldBe Set(10L)
    restored.disruptionObservations shouldBe car.disruptionObservations
  }
  it should "reject unsupported MICRO and capacity-model combinations" in {
    val f = new Fixture(List(RoadDisruption("flood", 0, 10)))
    f.state = f.state.copy(simulationMode = model.mobility.entity.state.enumeration.SimulationModeEnum.MICRO)
    intercept[IllegalArgumentException](f.handler.validate())
  }
  it should "offer a slowdown before registration and revalidate the accepted conditions" in {
    val f = new Fixture(List(RoadDisruption("slow", 0, 50, speedFactor = 0.5),
      RoadDisruption("worse", 20, 40, speedFactor = 0.25)))
    val entry = f.entry.copy(requestEntryOffer = true, nodeCapacityReserved = true)
    f.handler.beforeEntry(f.request(), entry) shouldBe false
    f.state.registered.size shouldBe 0
    val offer = f.sent.collectFirst { case d: LinkEntryOffer => d }.get
    offer.estimatedTravelTicks shouldBe offer.nominalTravelTicks * 2
    f.sent.collect { case d: model.mobility.entity.event.data.link.LinkCapacityFreedData => d }.size shouldBe 1
    f.sent.clear()
    f.handler.beforeEntry(f.request(), entry.copy(acceptedEntryOffer = Some(offer.token))) shouldBe true
    f.sent shouldBe empty
    f.tick = 20
    f.handler.beforeEntry(f.request(), entry.copy(acceptedEntryOffer = Some(offer.token))) shouldBe false
    f.sent.exists(_.isInstanceOf[LinkEntryOffer]) shouldBe true
    f.tick = 50; f.sent.clear()
    f.handler.beforeEntry(f.request(), entry.copy(acceptedEntryOffer = Some(offer.token))) shouldBe true
    f.sent shouldBe empty
  }
  it should "refuse newly closed passage even after the traveler accepted a valid slowdown offer" in {
    val f = new Fixture(List(RoadDisruption("slow", 0, 50, speedFactor = 0.5), RoadDisruption("block", 10, 30, closeEntry = true)))
    f.handler.beforeEntry(f.request(), f.entry.copy(requestEntryOffer = true))
    val offer = f.sent.head.asInstanceOf[LinkEntryOffer]
    f.tick = 10; f.sent.clear()
    f.handler.beforeEntry(f.request(), f.entry.copy(requestEntryOffer = true, acceptedEntryOffer = Some(offer.token))) shouldBe false
    f.sent.head shouldBe a[DisruptionEntryDenied]
    f.state.registered.size shouldBe 0
  }

  it should "checkpoint spatial MICRO hazards and deduplicate local observations after restoration" in {
    val f = new Fixture(List(RoadDisruption("spatial", 1, 20, closedLanes=List(0),
      fromPositionMeters=50,toPositionMeters=Some(70))))
    f.state = f.state.copy(simulationMode=model.mobility.entity.state.enumeration.SimulationModeEnum.MICRO,
      microEntry=model.mobility.entity.state.model.MicroEntryConfig(enabled=true)).initializeMicroLanes()
    f.handler.validate()
    f.state.vehiclesByLane(0).enqueue(model.mobility.entity.state.model.VehicleInLane(501,"mobility.actor.Car",10,0,0,5))
    f.tick=1; f.handler.observeMicro(1)
    f.sent.collect{case d:DisruptionObservation=>d.activeIds}.toList shouldBe List(List("spatial"))
    f.state=JsonUtil.fromJson[LinkState](JsonUtil.toJson(f.state))
    f.state.disruptions.head.toPositionMeters shouldBe Some(70.0)
    f.sent.clear(); f.handler.observeMicro(2)
    f.sent shouldBe empty
    f.tick=20; f.handler.observeMicro(20)
    f.sent.head.asInstanceOf[DisruptionObservation].activeIds shouldBe Nil
    f.handler.observeMicro(21)
    f.sent.size shouldBe 1
  }
  it should "avoid sending a false discovery to a vehicle already downstream" in {
    val f=new Fixture(List(RoadDisruption("upstream",1,20,blockPassage=true,
      fromPositionMeters=20,toPositionMeters=Some(40))))
    f.state=f.state.copy(simulationMode=model.mobility.entity.state.enumeration.SimulationModeEnum.MICRO,
      microEntry=model.mobility.entity.state.model.MicroEntryConfig(enabled=true)).initializeMicroLanes()
    f.state.vehiclesByLane(0).enqueue(model.mobility.entity.state.model.VehicleInLane(501,"mobility.actor.Car",80,5,0,5))
    f.tick=1;f.handler.observeMicro(1)
    f.sent shouldBe empty
    f.handler.beforeEntry(f.request(),f.entry.copy(initialPosition=80)) shouldBe true
  }

  private def microFixture(events: List[RoadDisruption]): Fixture = {
    val f=new Fixture(events)
    f.state=f.state.copy(simulationMode=model.mobility.entity.state.enumeration.SimulationModeEnum.MICRO,
      microEntry=model.mobility.entity.state.model.MicroEntryConfig(enabled=true)).initializeMicroLanes()
    f
  }
  it should "offer MICRO costs before occupancy and admit accepted conditions without a repeated offer" in {
    val f=microFixture(List(RoadDisruption("zone",0,100,speedFactor=.5,fromPositionMeters=50)))
    val entry=f.entry.copy(requestEntryOffer=true,initialVelocity=10,nodeCapacityReserved=true)
    f.handler.beforeEntry(f.request(),entry) shouldBe false
    val offer=f.sent.collectFirst{case o:LinkEntryOffer=>o}.get
    offer.nominalTravelTicks shouldBe 10
    offer.estimatedTravelTicks shouldBe 15
    offer.token.microSnapshot shouldBe true
    f.state.registered.size shouldBe 0
    f.state.pendingMicroEntries shouldBe empty
    f.sent.collect{case d:model.mobility.entity.event.data.link.LinkCapacityFreedData=>d.freedCount}.toList shouldBe List(1)
    f.sent.clear()
    f.handler.beforeEntry(f.request(),entry.copy(acceptedEntryOffer=Some(offer.token))) shouldBe true
    f.sent shouldBe empty
  }
  it should "requote a worsened MICRO queue but honor the accepted ceiling when traffic improves" in {
    val f=microFixture(List(RoadDisruption("zone",0,100,speedFactor=.5)))
    val entry=f.entry.copy(requestEntryOffer=true,initialVelocity=10)
    f.handler.beforeEntry(f.request(),entry)
    val first=f.sent.head.asInstanceOf[LinkEntryOffer]
    f.state.vehiclesByLane(0).enqueue(model.mobility.entity.state.model.VehicleInLane(600,"mobility.actor.Car",50,0,0,5))
    f.sent.clear()
    f.handler.beforeEntry(f.request(),entry.copy(acceptedEntryOffer=Some(first.token))) shouldBe false
    val worse=f.sent.head.asInstanceOf[LinkEntryOffer]
    worse.estimatedTravelTicks should be > first.estimatedTravelTicks
    f.state.vehiclesByLane(0).clear(); f.sent.clear()
    f.handler.beforeEntry(f.request(),entry.copy(acceptedEntryOffer=Some(worse.token))) shouldBe true
    f.sent shouldBe empty
  }
  it should "deny a selected blocked MICRO lane without a feasible bypass and recheck new whole-road closures" in {
    val f=microFixture(List(RoadDisruption("blocked-lane",0,100,closedLanes=List(0),fromPositionMeters=50)))
    val entry=f.entry.copy(requestEntryOffer=true,preferredLane=Some(0))
    f.handler.beforeEntry(f.request(),entry) shouldBe false
    f.sent.head shouldBe a[DisruptionEntryDenied]
    val g=microFixture(List(RoadDisruption("slow",0,100,speedFactor=.5),RoadDisruption("new",1,20,blockPassage=true)))
    g.handler.beforeEntry(g.request(),entry)
    val offer=g.sent.head.asInstanceOf[LinkEntryOffer]
    g.tick=1;g.sent.clear()
    g.handler.beforeEntry(g.request(),entry.copy(acceptedEntryOffer=Some(offer.token))) shouldBe false
    g.sent.head shouldBe a[DisruptionEntryDenied]
  }
  it should "ignore upstream zones for partial entry and retain MICRO consent through checkpoints" in {
    val f=microFixture(List(RoadDisruption("zone",0,100,speedFactor=.5,toPositionMeters=Some(40))))
    f.handler.beforeEntry(f.request(),f.entry.copy(initialPosition=80,requestEntryOffer=true)) shouldBe true
    f.sent shouldBe empty
    val token=EntryOfferToken(501,10,List("zone","other"),.7,30,microSnapshot=true)
    val car=CarState(startTick=0,origin=1,destination=2,actorType=ActorTypeEnum.Car,size=4.5)
    car.entryOfferConsent=Some(token)
    val restored=JsonUtil.fromJson[CarState](JsonUtil.toJson(car)).entryOfferConsent.get
    restored shouldBe token
    restored.covers(DisruptionObservation(10,4,true,.5,List("zone"))) shouldBe true
    restored.covers(DisruptionObservation(10,4,true,.5,List("new"))) shouldBe false
    restored.covers(DisruptionObservation(11,4,true,.5,List("zone"))) shouldBe false
  }

  it should "quote the actual MICRO integration period in runtime ticks" in {
    val f=microFixture(List(RoadDisruption("zone",0,100,speedFactor=.5,fromPositionMeters=50)))
    f.state=f.state.copy(microTimeStep=.1,microTicksPerGlobalTick=5)
    f.handler.beforeEntry(f.request(),f.entry.copy(initialVelocity=10,requestEntryOffer=true))
    val offer=f.sent.head.asInstanceOf[LinkEntryOffer]
    offer.nominalTravelTicks shouldBe 20
    offer.estimatedTravelTicks shouldBe 30
  }

  it should "track an admitted car before the first dynamic incident and revise its exit after early clearance" in {
    val owner = DynamicDisruptionSource(9000L, "civil.actor.CivilEnvironment")
    val f = new Fixture(Nil)
    f.state = f.state.copy(dynamicDisruptionConfig = DynamicDisruptionConfig(true, List(owner)))
    f.handler.validate()
    f.handler.beforeEntry(f.request(), f.entry) shouldBe true
    f.state.registered += model.mobility.entity.state.model.LinkRegister(501L, "mobility.actor.Car",
      ActorTypeEnum.Car, core.enumeration.CreationTypeEnum.LoadBalancedDistributed, 4.5)
    f.handler.admitted(f.request())
    f.state.disruptedTraversals.map(_.actorId) shouldBe List(501L)
    f.state.disruptedTraversals = List(MesoDisruptedTraversal(501L, "mobility.actor.Car", 0L, 100L))
    def update(revision: Long, begin: Long, end: Option[Long], spec: Option[RoadRestriction]) = {
      val data = OwnedDisruptionUpdate("crowd", revision, begin, end, spec)
      val event = ActorInteractionEvent(f.tick, 0L, owner.id, owner.classType, "", owner.classType,
        data = data, resourceId = "", seq = revision)
      f.handler.updateOwned(event, data).accepted shouldBe true
    }
    f.tick = 5L
    update(1L, 10L, Some(200L), Some(RoadRestriction(blockPassage = true)))
    f.tick = 10L
    f.handler.onTick()
    f.sent.last.asInstanceOf[DisruptedTraversalTiming].nextTick shouldBe 200L
    f.tick = 19L
    update(2L, 20L, None, None)
    f.state = JsonUtil.fromJson[LinkState](JsonUtil.toJson(f.state))
    f.tick = 20L
    f.handler.onTick()
    f.sent.last.asInstanceOf[DisruptedTraversalTiming].nextTick shouldBe 110L
    f.state.dynamicDisruptionLedger.slots.values.head.revision shouldBe 2L
  }

}
