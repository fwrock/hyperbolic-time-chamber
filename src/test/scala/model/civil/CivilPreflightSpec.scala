package org.interscity.htc.model.civil

import java.nio.file.Files
import org.interscity.htc.core.entity.configuration.{ ActorDataSource, DataSource }
import org.interscity.htc.core.enumeration.{ CreationTypeEnum, DataSourceTypeEnum }
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.{ Await, ExecutionContext }
import scala.concurrent.duration.*

class CivilPreflightSpec extends AnyFlatSpec with Matchers {
  private given ExecutionContext = ExecutionContext.global

  private def validate(namespace: String, plan: String, policy: String): Either[String, Unit] = {
    val file = Files.createTempFile("civil-preflight-", ".json")
    try {
      val actorClass = s"civil.coupling.mobility.$namespace.Civilian"
      Files.writeString(file, s"""[{
        "id": 1, "typeActor": "$actorClass",
        "data": {"dataType": "model.$namespace.entity.state.PersonState", "content": {
          "originalPlan": [$plan],
          "civil": {"config": {"enabled": true, "destinationNodeId": 2, "resumePolicy": "$policy"}}
        }}
      }]""")
      val source = ActorDataSource("civil", actorClass, CreationTypeEnum.LoadBalancedDistributed,
        DataSource(DataSourceTypeEnum.json, Map("path" -> file.toString)))
      if (namespace == "hybrid") {
        import org.interscity.htc.core.actor.manager.load.ScenarioPreflightValidator
        import org.interscity.htc.model.hybrid.decision.ScenarioValidationContext
        Await.result(ScenarioPreflightValidator.validate(List(source), ScenarioValidationContext(true, true)), 5.seconds)
          .left.map(_.message)
      } else {
        import org.interscity.htc.model.mobility.decision.{ MobilityScenarioPreflight, ScenarioValidationContext }
        Await.result(MobilityScenarioPreflight.validate(List(source), ScenarioValidationContext(true, true)), 5.seconds)
          .left.map(_.message)
      }
    } finally Files.deleteIfExists(file)
  }

  "Civil preflight" should "stream civilian plans through the selected model's ordinary strategy validation" in {
    val plan = """
      {"kind": "Activity", "activityType": "home", "nodeId": 1, "endTime": {"kind": "AtTick", "tick": 100}},
      {"kind": "PendingDecision", "decision": {"allowedModes": ["Walk"], "strategyId": "unknown-civil-strategy"}}
    """
    for (namespace <- List("hybrid", "mobility")) {
      val result = validate(namespace, plan, "InterruptedActivity")
      result.isLeft shouldBe true
      result.left.toOption.get should include("unknown-civil-strategy")
    }
  }

  it should "reject unsafe fixed-vehicle resumption before any civilian actors are created" in {
    for (namespace <- List("hybrid", "mobility")) {
      val plan = s"""
        {"kind": "Activity", "activityType": "home", "nodeId": 1, "endTime": {"kind": "AtTick", "tick": 100}},
        {"kind": "PrivateVehicleLeg", "mode": "Car", "vehicle": {"id": 9, "classType": "$namespace.actor.Car"}},
        {"kind": "Activity", "activityType": "work", "nodeId": 2, "endTime": {"kind": "AtTick", "tick": 200}}
      """
      validate(namespace, plan, "InterruptedActivity") shouldBe Right(())
      val error = the[IllegalArgumentException] thrownBy validate(namespace, plan, "NextActivity")
      error.getMessage should include("NextActivity")
      error.getMessage should include("fixed private-vehicle")
    }
  }
}
