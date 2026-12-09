package org.interscity.htc.model.civil

import com.typesafe.config.ConfigFactory
import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.entity.event.{ FinishEvent, SpontaneousEvent }
import org.interscity.htc.core.entity.event.control.load.InitializeEvent
import org.interscity.htc.core.entity.event.data.InitializeData
import org.interscity.htc.core.enumeration.{ CreationTypeEnum, TimeManagerTypeEnum }
import org.interscity.htc.core.modelbinding.ModelBindings
import org.htc.protobuf.core.entity.event.control.execution.RegisterActorEvent
import org.htc.protobuf.core.entity.event.control.load.InitializeEntityAckEvent
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestProbe
import org.interscity.htc.core.util.actor.ActorCreatorUtil
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.core.util.str.StringUtil
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable
import scala.concurrent.duration.*

class NativeCivilianLoadSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private implicit val system: ActorSystem = ActorSystem("NativeCivilianLoadSpec",
    ConfigFactory.parseString("pekko.actor.provider = local\npekko.actor.fail-mixed-versions = off").withFallback(ConfigFactory.load()))
  override def afterAll(): Unit = { system.terminate(); () }

  "The native civilian selected by model namespace" should "initialize raw scenario content and execute social wakes through HTC" in {
    val tm = TestProbe()
    val creator = TestProbe()
    val actor = ActorCreatorUtil.createActor(system, StringUtil.getModelClassName("civil.actor.Civilian"),
      Properties(entityId = "1", resourceId = "civil-load", actorType = CreationTypeEnum.PoolDistributed))
    val content = JsonUtil.fromJson[java.util.LinkedHashMap[String, Object]]("""{
      "originalPlan": [
        {"kind": "Activity", "activityType": "home", "nodeId": 1,
          "endTime": {"kind": "Duration", "ticks": 1000}}
      ],
      "civil": {"config": {
        "enabled": true, "evaluationIntervalTicks": 10,
        "evaluationEndTick": 100, "participationTick": 10,
        "destinationNodeId": 1, "participationDurationTicks": 20
      }}
    }""")
    actor ! InitializeEvent("1", creator.ref, InitializeData(data = content, resourceId = "civil-load",
      creatorManager = creator.ref, reporters = mutable.Map.empty,
      timeManagers = mutable.Map(TimeManagerTypeEnum.DISCRETE_EVENT -> tm.ref)))
    creator.expectMsgType[InitializeEntityAckEvent](5.seconds)
    val registered = tm.expectMsgType[RegisterActorEvent](5.seconds)
    StringUtil.getModelClassNameWithoutPackage(registered.identify.get.classType) shouldBe
      s"civil.coupling.mobility.${ModelBindings.active.namespace}.Civilian"
    for ((tick, expected) <- List(0L -> 10L, 10L -> 11L, 11L -> 20L, 20L -> 30L, 30L -> 31L,
      31L -> 32L, 32L -> 33L, 33L -> 40L, 40L -> 50L, 50L -> 60L,
      60L -> 70L, 70L -> 80L, 80L -> 90L, 90L -> 1000L)) {
      actor ! SpontaneousEvent(tick, tm.ref)
      val finished = tm.expectMsgType[FinishEvent](5.seconds)
      withClue(s"wake=$tick: ") { finished.scheduleTick shouldBe Some(expected.toString) }
      finished.destruct shouldBe false
      tm.expectNoMessage(30.millis)
    }
    actor ! SpontaneousEvent(1000L, tm.ref)
    val finished = tm.expectMsgType[FinishEvent](5.seconds)
    finished.scheduleTick shouldBe None
    finished.destruct shouldBe true
    system.stop(actor)
  }
}
