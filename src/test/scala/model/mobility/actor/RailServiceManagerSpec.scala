package org.interscity.htc.model.mobility.actor

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestActorRef
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.mobility.entity.state.SubwayStationState
import org.interscity.htc.model.rail.entity.event.data.RegisterRailStationData
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.{RailServiceKey, RailStationAssignment, RailStationBinding, RailStationService}
import org.interscity.htc.model.rail.support.RailStationRegistration
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class RailServiceManagerSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit lazy val system: ActorSystem = ActorSystem("mobilityRailServiceManagerSpec",
    ConfigFactory.parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }

  "the mobility rail operator" should "register declared stations, reject foreign model sources and finish every periodic dispatch" in {
    val assignment = RailStationAssignment(1L, true, List(RailServiceKey("A", "outbound")))
    val actor = TestActorRef(new RailServiceManagerProbe(Properties(entityId = "10", resourceId = "test",
      timeManagers = mutable.Map.empty)), "10").underlyingActor
    actor.install(RailServiceManagerState(lines = List("A"), stations = List(assignment)))
    val registration = ActorInteractionEvent(0L, 0L, 1L, "mobility.actor.SubwayStation", "/station",
      "mobility.actor.SubwayStation", data = RegisterRailStationData(assignment), resourceId = "test")
    actor.actInteractWith(registration.copy(actorClassType = "hybrid.actor.SubwayStation"))
    actor.snapshot.registeredStations shouldBe empty
    actor.actInteractWith(registration)
    actor.actInteractWith(registration)
    actor.snapshot.registrationComplete shouldBe true
    for (tick <- List(0L, 60L, 120L, 125L)) {
      actor.at(tick)
      actor.actSpontaneous(SpontaneousEvent(tick, null))
    }
    actor.finishes.toList shouldBe List(Some(60L), Some(120L), None, None)
    actor.snapshot.evaluationCount shouldBe 3L
  }

  "station bindings" should "retain legacy station input and register shared management separately from line ownership" in {
    val legacy = """{"startTick":0,"name":"shared","nodeId":100,"terminal":false,"garage":true,
      "lines":{"A":{"interval":60},"B":{"interval":120}},"subways":{},"linesRoute":{}}"""
    val station = JsonUtil.fromJson[SubwayStationState](legacy)
    station.railBinding shouldBe None
    val binding = RailStationBinding(10L, List(
      RailStationService(RailServiceKey("A", "outbound"), 10L),
      RailStationService(RailServiceKey("B", "inbound"), 20L, dispatch = true)))
    val restored = JsonUtil.fromJson[SubwayStationState](JsonUtil.toJson(station.copy(railBinding = Some(binding))))
    restored.railBinding shouldBe Some(binding)
    val stationActor = TestActorRef(new RailStationRegistrationProbe(Properties(entityId = "1", resourceId = "test",
      timeManagers = mutable.Map.empty)), "1").underlyingActor
    stationActor.install(restored)
    stationActor.handlePostLoadRegistration()
    val registrations = stationActor.sent.filter(_._2 == "mobility.actor.RailServiceManager")
    registrations.map(_._1).toSet shouldBe Set(10L, 20L)
    registrations.foreach(_._4 shouldBe "RegisterRailStation")
    val messages = registrations.map { case (id, _, data, _) => id -> data.asInstanceOf[RegisterRailStationData] }.toMap
    messages(10L).assignment.managesStation shouldBe true
    messages(20L).assignment.managesStation shouldBe false
    messages(20L).assignment.dispatchServices shouldBe List(RailServiceKey("B", "inbound"))
    an[IllegalArgumentException] should be thrownBy station.copy(garage = false, railBinding = Some(binding))
    an[IllegalArgumentException] should be thrownBy station.copy(railBinding = Some(binding.copy(services = binding.services.take(1))))
  }
  "station commands" should "enforce management authority, publish once after application and answer visits with the effective permission" in {
    val station = TestActorRef(new RailStationRegistrationProbe(Properties(entityId = "102", resourceId = "test",
      timeManagers = mutable.Map.empty)), "102").underlyingActor
    val binding = RailStationBinding(10, List(RailStationService(RailServiceKey("A", "outbound"), 10)))
    station.install(SubwayStationState(0, "shared", 100, false, false,
      mutable.Map("A" -> org.interscity.htc.model.mobility.entity.state.model.SubwayLineInformation(60)), mutable.Map.empty, mutable.Map.empty,
      railBinding = Some(binding)))
    val command = org.interscity.htc.model.rail.entity.event.data.SetStationRestriction(
      org.interscity.htc.model.rail.entity.event.enumeration.RailRestrictionCause.Protest, 1, true)
    def request(source: Long, kind: String, data: AnyRef) = ActorInteractionEvent(10, 0, source, kind, "source", kind,
      data = data, resourceId = "test", seq = 9)
    station.actInteractWith(request(11, "mobility.actor.RailServiceManager", command))
    station.snapshot.railControl.accessAllowed shouldBe true
    station.notices shouldBe empty
    station.actInteractWith(request(10, "mobility.actor.RailServiceManager", command))
    station.snapshot.railControl.accessAllowed shouldBe false
    station.notices.size shouldBe 1
    station.actInteractWith(request(10, "mobility.actor.RailServiceManager", command))
    station.notices.size shouldBe 1
    station.actInteractWith(request(20, "mobility.actor.Subway",
      org.interscity.htc.model.rail.entity.event.data.RailStationVisitRequest(5, "A")))
    val response = station.sent.last._3.asInstanceOf[org.interscity.htc.model.rail.entity.event.data.RailStationVisitResponse]
    response.alightingAllowed shouldBe false
    response.requestSeq shouldBe 9L
  }

}
