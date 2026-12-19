package org.interscity.htc
package core.actor.manager.load

import core.entity.actor.{ ActorDataSimulation, ActorSimulation }
import core.entity.configuration.{ ActorDataSource, DataSource }
import core.entity.control.loadbalance.SpatialBounds
import core.enumeration.{ CreationTypeEnum, DataSourceTypeEnum }
import core.util.json.JsonUtil
import org.scalatest.funsuite.AnyFunSuite

import java.nio.file.Files

class ConkScenarioSpec extends AnyFunSuite {
  test("preflight resolves references independently of load order and publishes explicit unlocated assignments") {
    def actor(id: Long, name: String, data: Map[String, Any],
      creation: CreationTypeEnum = CreationTypeEnum.LoadBalancedDistributed): ActorSimulation =
      ActorSimulation(id, s"$name-$id", s"hybrid.actor.$name", creationType = creation,
        data = ActorDataSimulation(s"model.hybrid.entity.state.${name}State", data))

    val records = Vector(
      actor(10L, "Link", Map("startTick" -> 0L, "from" -> 1L, "to" -> 2L,
        "length" -> 10.0, "lanes" -> 1, "speedLimit" -> 10.0, "capacity" -> 10.0, "freeSpeed" -> 10.0)),
      actor(11L, "Car", Map("startTick" -> 0L, "origin" -> 1L, "size" -> 4.5, "actorType" -> "Car")),
      actor(12L, "Car", Map("startTick" -> 0L, "origin" -> 99L, "size" -> 4.5, "actorType" -> "Car")),
      actor(13L, "RoutingService", Map.empty),
      actor(14L, "RoutingService", Map.empty, CreationTypeEnum.PoolDistributed),
      actor(1L, "Node", Map("startTick" -> 0L, "longitude" -> 0.125, "latitude" -> 0.25, "links" -> Nil)),
      actor(2L, "Node", Map("startTick" -> 0L, "longitude" -> 0.375, "latitude" -> 0.25, "links" -> Nil))
    )
    val path = Files.createTempFile("conk-actors-", ".json")
    try {
      Files.writeString(path, JsonUtil.toJson(records))
      val source = ActorDataSource("fixture", "hybrid.actor.Car", CreationTypeEnum.LoadBalancedDistributed,
        DataSource(DataSourceTypeEnum.json, Map("path" -> path.toString)))
      val prepared = ConkScenario.prepare(List(source), Vector("node-a", "node-b"), SpatialBounds(0, 0, 1, 1), 8, 0.1)
      val rows = prepared.assignments.map(row => row.entityId -> row).toMap
      assert(rows.keySet == Set("1", "2", "10", "11", "12", "13"))
      assert(rows("10").position.contains(0.25 -> 0.25))
      assert(rows("11").shardId == rows("1").shardId)
      assert(rows("12").position.isEmpty && rows("13").position.isEmpty)
      assert(rows("12").shardId == "conk-unlocated-0")
      assert(prepared.unresolvedByType.values.toList == List(1))
      assert(prepared.nonSpatial == 1)
      assert(prepared.placement.plan.loads.sum == 4.0)
      val degree = model.hybrid.HybridModelBindings.degreeEstimator(1.0, 1.0)
      val weighted = ConkScenario.prepare(List(source), Vector("node-a", "node-b"),
        SpatialBounds(0, 0, 1, 1), 8, 0.1, Some(degree))
      assert(weighted.placement.plan.loads.sum == 6.0)
    } finally Files.deleteIfExists(path)
  }
}
