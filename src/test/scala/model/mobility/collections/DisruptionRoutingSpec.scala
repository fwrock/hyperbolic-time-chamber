package org.interscity.htc
package model.mobility.collections

import model.mobility.entity.state.model.{EdgeGraph, NodeGraph}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DisruptionRoutingSpec extends AnyFlatSpec with Matchers {
  "Routing with traveler knowledge" should "exclude a forbidden edge rather than merely penalize it" in {
    def node(id: Long) = NodeGraph(id, "r", "Node", 0, 0)
    def edge(id: Long) = EdgeGraph(id, "r", "Link", 100)
    val graph = Graph.empty[NodeGraph, Double, EdgeGraph].addEdge(node(1), node(3), 1, edge(10))
      .addEdge(node(1), node(2), 2, edge(11)).addEdge(node(2), node(3), 2, edge(12))
    val data = LoadedGraphData(graph, graph.vertices.map(n => n.id -> n).toMap, graph.edges.map(e => e.label.id -> e.label).toMap)
    val compact = CompactGraph.fromLoaded(data)
    def route(exclusions: Set[Long]) = compact.aStarALT(1, 3, (_, _) => 0.0, useDynamicWeights = false,
      excludedLinks = exclusions)
    route(Set.empty).get._2.map(_._1).toList shouldBe List(10L)
    route(Set(10L)).get._2.map(_._1).toList shouldBe List(11L, 12L)
    route(Set(10L, 11L)) shouldBe None
    route(Set.empty).get._2.map(_._1).toList shouldBe List(10L)
  }
  it should "minimize supplied time estimates even when distance weights favor another route" in {
    def node(id: Long) = NodeGraph(id, "r", "Node", 0, 0)
    def edge(id: Long) = EdgeGraph(id, "r", "Link", 100)
    val graph = Graph.empty[NodeGraph, Double, EdgeGraph].addEdge(node(1), node(3), 1, edge(10))
      .addEdge(node(1), node(2), 200, edge(11)).addEdge(node(2), node(3), 200, edge(12))
    val data = LoadedGraphData(graph, graph.vertices.map(n => n.id -> n).toMap, graph.edges.map(e => e.label.id -> e.label).toMap)
    val compact = CompactGraph.fromLoaded(data)
    compact.shortestByCost(1, 3, id => if (id == 10) 100 else 10).get.map(_._1) shouldBe List(11L, 12L)
    compact.shortestByCost(1, 3, _ => Double.PositiveInfinity) shouldBe None
  }

}
