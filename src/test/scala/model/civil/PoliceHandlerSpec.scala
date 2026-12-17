package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.coupling.mobility.PoliceMobilityPort
import org.interscity.htc.model.civil.entity.event.RequestCivilArrest
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.{ PoliceHandler, CivilRandom }
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class PoliceHandlerSpec extends AnyFlatSpec with Matchers {
  private class Port(config: PoliceConfig) extends PoliceMobilityPort {
    var police = PoliceState(config)
    var tick = 0L
    val requests = mutable.Buffer.empty[RequestCivilArrest]
    val patrol = mutable.Buffer.empty[Long]
    val ordering = mutable.Buffer.empty[String]
    var routeAvailable = true
    def updatePolice(p: PoliceState): Unit = police = p
    def id: Long = 7L
    def nodeId: Option[Long] = Some(1L)
    def canAct: Boolean = police.pendingAction.isEmpty
    def requestArrest(request: RequestCivilArrest): Unit = { ordering += "arrest"; requests += request; () }
    def publishPresence(stationary: Boolean): Unit = { ordering += "presence"; () }
    def beginPatrol(destination: Long, dwell: Long): Boolean = { patrol += destination; routeAvailable }
    def report(data: Map[String, Any], label: String): Unit = ()
  }
  private val config = PoliceConfig(enabled = true, environment = Some(CivilEnvironmentRef(500)),
    minimumJailTicks = 5, maximumJailTicks = 5)

  "Police actions" should "persist one pending action without advancing the native activity" in {
    val p = new Port(config)
    val handler = new PoliceHandler(p)
    handler.activityWaiting(500)
    p.requests.size shouldBe 1
    p.requests.head.durationTicks shouldBe 5L
    p.police.pendingAction.map(_.requestId) shouldBe Some(1L)
    handler.beforeMobilityWake() shouldBe None
    p.requests.size shouldBe 1
    p.police = JsonUtil.fromJson[PoliceState](JsonUtil.toJson(p.police)).copy(pendingAction = None)
    handler.outcomeReceived(CivilArrestOutcome(reason = CivilArrestReason.NoTarget)) shouldBe 60L
    p.police.mobilityWakeTick shouldBe Some(500L)
  }

  it should "honor the action window and probability-zero control without sending requests" in {
    val p = new Port(config.copy(arrestProbability = 0, actionStartTick = 10, actionEndTick = 100))
    val handler = new PoliceHandler(p)
    handler.activityWaiting(500) shouldBe 10L
    p.requests shouldBe empty
    p.tick = 10
    handler.beforeMobilityWake() shouldBe Some(70L)
    p.requests shouldBe empty
    p.tick = 70
    handler.beforeMobilityWake() shouldBe Some(100L)
  }

  it should "cycle configured patrol nodes and retain physical state when a route is unavailable" in {
    val p = new Port(config.copy(patrolNodes = List(2L, 3L)))
    val handler = new PoliceHandler(p)
    handler.planFinished() shouldBe Some(1L)
    p.police.patrolIndex shouldBe 1
    p.tick = 10
    handler.planFinished() shouldBe Some(11L)
    p.patrol.toList shouldBe List(2L, 3L)
    p.routeAvailable = false
    p.tick = 20
    handler.planFinished() shouldBe Some(80L)
    p.police.routineFinished shouldBe true
    p.police.patrolIndex shouldBe 0
  }

  it should "publish on-duty presence before requesting the first arrest at a delayed window start" in {
    val p = new Port(config.copy(actionStartTick = 40))
    val handler = new PoliceHandler(p)
    handler.activityWaiting(500) shouldBe 40L
    p.requests shouldBe empty
    p.ordering.clear()
    p.tick = 40
    handler.beforeMobilityWake()
    p.ordering.toList shouldBe List("presence", "arrest")
  }

  it should "derive bounded sentences reproducibly and reject invalid configuration" in {
    val first = (0L until 100L).map(CivilRandom.duration(_, 2L, 9L))
    first shouldBe (0L until 100L).map(CivilRandom.duration(_, 2L, 9L))
    all(first) should be >= 2L
    all(first) should be <= 9L
    an[IllegalArgumentException] should be thrownBy config.copy(minimumJailTicks = 0)
    an[IllegalArgumentException] should be thrownBy config.copy(arrestProbability = 1.1)
    an[IllegalArgumentException] should be thrownBy config.copy(actionIntervalTicks = 0)
    an[IllegalArgumentException] should be thrownBy config.copy(environment = None)
    PoliceConfig.fromConfig(ConfigFactory.load()).enabled shouldBe false
  }
  it should "keep a Lemos officer busy only during confrontation and support a zero jail sentence" in {
    val p = new Port(config.copy(actionIntervalTicks = 1, minimumJailTicks = 0, maximumJailTicks = 0,
      lemos = Some(LemosPolicingConfig(confrontationCycles = 2, cycleTicks = 2))))
    val handler = new PoliceHandler(p)
    handler.activityWaiting(500)
    p.requests.head.durationTicks shouldBe 0L
    p.requests.head.confrontationTicks shouldBe 4L
    p.requests.head.lemosCapture shouldBe true
    p.police = p.police.copy(pendingAction = None)
    handler.outcomeReceived(CivilArrestOutcome(accepted = true, releaseTick = Some(4), confrontationUntilTick = Some(4))) shouldBe 4L
    p.police = JsonUtil.fromJson[PoliceState](JsonUtil.toJson(p.police))
    p.tick = 2
    handler.beforeMobilityWake() shouldBe Some(4L)
    p.requests.size shouldBe 1
    p.tick = 4
    handler.beforeMobilityWake() shouldBe None
    p.requests.size shouldBe 2
    p.police.busyUntilTick shouldBe None
    (0L until 100).map(CivilRandom.durationIncludingZero(_, 0, 0)).distinct shouldBe Vector(0L)
  }

}
