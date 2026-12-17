package org.interscity.htc.model.mobility.actor

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestActorRef
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ActorInteractionEvent, SpontaneousEvent}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.mobility.entity.state.SubwayState
import org.interscity.htc.model.mobility.entity.state.enumeration.MovableStatusEnum.Moving
import org.interscity.htc.model.rail.entity.configuration.RailTechnicalHold
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.entity.event.data.*
import org.htc.protobuf.core.entity.actor.Identify
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class RailTechnicalSubwaySpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("mobilityRailTechnical", ConfigFactory.parseString(
    "pekko.actor.provider=local\npekko.actor.fail-mixed-versions=off\nhtc.shared-state.enabled=false").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }
  private val serviceKey = RailServiceKey("A", "outbound")
  private def state = {
    val s = SubwayState(0, 200, 4, 10, stopTime = 10, origin = 1, destination = 3, line = "A",
      subwayStations = mutable.Map(17L -> 3L), passengers = mutable.Map(301L -> Identify(id = 301, classType = "mobility.actor.Person")),
      railOperatorId = Some(10), serviceDirection = "outbound", railMotion = Some(RailVehicleMotion(100, 0)))
    s.status = Moving
    s.currentLinkLength = 1000
    s.movableCurrentPath = Some(19L -> 3L)
    s
  }
  private def actor(name: String) = TestActorRef(new RailTechnicalSubwayProbe(Properties(entityId = name,
    resourceId = "test", reporters = mutable.Map.empty, timeManagers = mutable.Map.empty)), name).underlyingActor

  "the mobility technical stop" should "hold passengers, reject premature arrival and restore progress across a snapshot" in {
    val train = actor("201")
    val initial = state
    initial.railTechnicalSchedule = RailTechnicalSchedule(1, List(RailTechnicalHold("repair", serviceKey, 20, 50)))
    train.install(initial)
    train.at(100)
    train.actSpontaneous(SpontaneousEvent(100, null))
    train.finishes.last shouldBe Some(130L)
    train.snapshot.distance shouldBe 0.0
    train.snapshot.passengers.size shouldBe 1
    train.install(JsonUtil.fromJson[SubwayState](JsonUtil.toJson(train.snapshot)))
    train.at(110)
    train.actSpontaneous(SpontaneousEvent(110, null))
    train.snapshot.distance shouldBe 0.0
    train.at(130)
    train.actSpontaneous(SpontaneousEvent(130, null))
    train.snapshot.distance shouldBe 1000.0
    train.snapshot.pendingRailVisit.nonEmpty shouldBe true
    train.snapshot.passengers.size shouldBe 1
    train.at(131)
    train.actSpontaneous(SpontaneousEvent(131, null))
    train.snapshot.distance shouldBe 1000.0
    train.snapshot.pendingRailVisit.nonEmpty shouldBe true
  }

  it should "apply a newly received failure to the remaining traversal only and ignore duplicate commands" in {
    val train = actor("202")
    train.install(state)
    train.at(25)
    val command = SetRailTechnicalSchedule(RailTechnicalSchedule(1, List(RailTechnicalHold("failure", serviceKey, 25, 45))))
    val event = ActorInteractionEvent(25, 0, 10, "mobility.actor.RailServiceManager", "operator", "mobility.actor.RailServiceManager",
      data = command, resourceId = "test")
    train.actInteractWith(event)
    train.snapshot.railMotion.get.remainingTicks shouldBe 75.0
    train.wakes.last shouldBe 45L
    train.actInteractWith(event)
    train.wakes.size shouldBe 1
    train.at(100)
    train.actSpontaneous(SpontaneousEvent(100, null))
    train.snapshot.distance shouldBe 0.0
    train.finishes.last shouldBe Some(120L)
    train.at(120)
    train.actSpontaneous(SpontaneousEvent(120, null))
    train.snapshot.distance shouldBe 1000.0
  }
}
