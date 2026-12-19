package org.interscity.htc
package core.actor.manager.load

import com.fasterxml.jackson.databind.JsonNode
import core.entity.state.BaseState
import core.modelbinding.InitialWorkloadEstimator
import core.util.json.JsonUtil

import java.nio.file.{ Files, Path }
import scala.jdk.CollectionConverters.*

private[load] object BetweennessWeights {
  def read(path: Path, nodeFactor: Double, linkFactor: Double): InitialWorkloadEstimator = {
    val artifact = JsonUtil.convertValue[JsonNode](Files.readString(path))
    require(artifact.path("format").asText() == "htc-conk-betweenness-v1" &&
      artifact.path("normalization").asText() == "mean-per-kind", "invalid CONK betweenness score format")

    def weights(key: String, factor: Double): Map[Long, Double] = {
      val entries = artifact.path(key)
      require(entries.isObject, s"missing CONK betweenness score map '$key'")
      entries.fields().asScala.map { entry =>
        val id = entry.getKey.toLong
        val value = entry.getValue
        require(id.toString == entry.getKey && value.isNumber && value.asDouble().isFinite &&
          value.asDouble() >= 0.0, s"invalid CONK betweenness score for '${entry.getKey}'")
        val weight = 1.0 + factor * value.asDouble()
        require(weight.isFinite, s"CONK betweenness weight overflow for '$id'")
        id -> weight
      }.toMap
    }

    val nodes = weights("nodes", nodeFactor)
    val links = weights("links", linkFactor)
    require(nodes.nonEmpty && !links.keysIterator.exists(nodes.contains),
      "CONK betweenness must have nodes and disjoint node and link IDs")
    val byId = nodes ++ links
    new InitialWorkloadEstimator {
      def observe(entityId: Long, state: BaseState): Unit = ()
      def weight(entityId: Long): Double = byId.getOrElse(entityId, 1.0)
    }
  }
}
