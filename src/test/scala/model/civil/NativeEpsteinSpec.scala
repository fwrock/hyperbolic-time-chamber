package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ ActorInteractionEvent, FinishEvent, SpontaneousEvent }
import org.interscity.htc.core.entity.event.control.load.InitializeEvent
import org.interscity.htc.core.entity.event.control.report.ReportEvent
import org.interscity.htc.core.entity.event.data.InitializeData
import org.interscity.htc.core.enumeration.{ CreationTypeEnum, ReportTypeEnum, TimeManagerTypeEnum }
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.disruption.*
import org.htc.protobuf.core.entity.event.control.execution.RegisterActorEvent
import org.htc.protobuf.core.entity.event.control.load.InitializeEntityAckEvent
import org.apache.pekko.actor.{ ActorRef, ActorSystem, Props }
import org.apache.pekko.serialization.SerializationExtension
import org.apache.pekko.testkit.TestProbe
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable
import scala.concurrent.duration.*

class NativeEpsteinSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("NativeEpsteinSpec", ConfigFactory.parseString("""
    pekko.actor.provider = local
    pekko.actor.fail-mixed-versions = off
    htc.report-manager.default-strategy = csv
    htc.report-manager.default-enabled = true
  """).withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }

  "Native Epstein integration" should "activate, withdraw on local policing and participate again when it clears" in {
    val tm = TestProbe()
    val creator = TestProbe()
    val reports = TestProbe()
    val sinks = mutable.Map(ReportTypeEnum.csv -> reports.ref, ReportTypeEnum.parquet -> reports.ref,
      ReportTypeEnum.json -> reports.ref, ReportTypeEnum.clickhouse -> reports.ref)
    def create(id: Long, actorClass: String): ActorRef = system.actorOf(Props(
      Class.forName(StringUtil.getModelClassName(actorClass)), Properties(entityId = id.toString,
        resourceId = "epstein", actorType = CreationTypeEnum.PoolDistributed)), id.toString)
    val environment = create(9000L, CivilActorClasses.Environment)
    val civilian = create(9001L, CivilActorClasses.CivilianAlias)
    def initialize(actor: ActorRef, id: Long, content: Any): Unit = {
      actor ! InitializeEvent(id.toString, creator.ref, InitializeData(content, "epstein", creator.ref,
        reporters = sinks, timeManagers = mutable.Map(TimeManagerTypeEnum.DISCRETE_EVENT -> tm.ref)))
      creator.expectMsgType[InitializeEntityAckEvent](5.seconds)
    }
    initialize(environment, 9000L, CivilEnvironmentState(legitimacy = 0.0,
      policeDeployments = List(CivilPoliceDeployment(1L, 1, 10L, 20L))))
    val content = JsonUtil.fromJson[java.util.LinkedHashMap[String, Object]]("""{
      "originalPlan": [{"kind":"Activity","activityType":"home","nodeId":1,
        "endTime":{"kind":"Duration","ticks":1000}}],
      "civil":{"config":{
        "enabled":true,"behavior":"Epstein","evaluationIntervalTicks":10,"evaluationEndTick":100,
        "destinationNodeId":1,"participationDurationTicks":100,
        "environment":{"id":9000,"actorType":"PoolDistributed"},
        "epstein":{"hardship":0.9,"riskAversion":1.0}
      }}
    }""")
    initialize(civilian, 9001L, content)
    tm.expectMsgType[RegisterActorEvent](5.seconds)

    def wake(tick: Long, expected: Long, observation: Boolean): Unit = {
      civilian ! SpontaneousEvent(tick, tm.ref)
      val first = tm.expectMsgType[FinishEvent](5.seconds)
      val last = if (observation) {
        first.scheduleTick shouldBe None
        first.awaitingReply shouldBe true
        tm.expectMsgType[FinishEvent](5.seconds)
      } else first
      withClue(s"wake $tick: ") { last.scheduleTick shouldBe Some(expected.toString) }
      tm.expectNoMessage(30.millis)
    }
    def decision(active: Boolean, police: Int): Unit = {
      val report = reports.fishForMessage(5.seconds) {
        case r: ReportEvent => r.label == "civil_epstein_decision"
        case _ => false
      }.asInstanceOf[ReportEvent]
      val values = report.data.asInstanceOf[Map[String, Any]]
      values("active") shouldBe active
      values("police") shouldBe police
    }
    wake(0L, 1L, observation = true)
    decision(active = true, police = 0)
    wake(1L, 10L, observation = false)
    wake(10L, 11L, observation = true)
    decision(active = false, police = 1)
    wake(11L, 12L, observation = false)
    wake(12L, 20L, observation = false)
    wake(20L, 21L, observation = true)
    decision(active = true, police = 0)
    system.stop(civilian)
    system.stop(environment)
  }

  it should "serialize civil, custody and dynamic road payloads through the configured wire serializer" in {
    val serializer = SerializationExtension(system)
    val payloads = List(ObserveCivilNeighborhood(7L, 1L),
      CivilNeighborhoodObserved(7L, 9L, CivilNeighborhoodObservation(10L, 1L, 3, 1, 0.8)),
      CivilPresenceChanged(1L, CivilStatus.Active, true, ParticipationPhase.Present),
      PolicePresenceChanged(1L, true),
      RequestCivilArrest(1L, 1L, PoliceVision.CoLocated, true, PoliceTargetSelection.Uniform, 42L, 10L),
      CivilArrestResult(1L, 19L, CivilArrestOutcome(Some("arrest-1"),
        Some(CivilEntityRef(9001L, CivilActorClasses.CivilianAlias)), true, CivilArrestReason.Accepted, Some(20L))),
      DetainCivilian("arrest-1", 1L, 10L),
      CivilDetentionReply("arrest-1", 19L, true, CivilArrestReason.Accepted, Some(20L)),
      CivilCustodyReleased("arrest-1"),
      OwnedDisruptionUpdate("site", 1L, 11L, Some(30L), Some(RoadRestriction(blockPassage = true))),
      OwnedDisruptionAck("site", 1L, 19L, true, OwnedDisruptionReason.Applied, 1L),
      DisruptedTraversalTiming(5L, 20L, DisruptionObservation(1L, 10L, true, 1.0, Nil)))
    payloads.foreach { payload =>
      val bytes = serializer.serialize(payload).get
      serializer.deserialize(bytes, payload.getClass).get shouldBe payload
      val frame = ActorInteractionEvent(tick = 10L, lamportTick = 11L, actorRefId = 9000L,
        shardRefId = StringUtil.getModelClassName(CivilActorClasses.Environment), actorPathRef = "9000",
        actorClassType = CivilActorClasses.Environment,
        eventType = "CivilNeighborhoodObserved", data = payload, resourceId = "epstein", seq = 19L)
      serializer.deserialize(serializer.serialize(frame).get, classOf[ActorInteractionEvent]).get shouldBe frame
    }
  }
}
