package org.interscity.htc
package core.entity.state

import org.scalatest.funsuite.AnyFunSuite

class SpatialStateSpec extends AnyFunSuite {
  private val origin = SpatialPosition(-46.6, -23.6)
  private val destination = SpatialPosition(-46.4, -23.4)
  private val nodes = Map(101L -> origin, 102L -> destination)

  test("nodes expose coordinates in x/y order and links resolve the midpoint without starting actors") {
    val node = model.hybrid.entity.state.NodeState(
      startTick = 0L, latitude = origin.y, longitude = origin.x, links = Nil)
    val road = model.hybrid.entity.state.LinkState(
      startTick = 0L, from = 101L, to = 102L, length = 50, lanes = 1, speedLimit = 10, capacity = 1, freeSpeed = 10)
    val rail = model.mobility.entity.state.RailLinkState(
      startTick = 0L, from = 101L, to = 102L, length = 50, lanes = 1, speedLimit = 10, capacity = 1, freeSpeed = 10)

    assert(node.initialSpatialPosition(_ => None).contains(origin))
    for (link <- List[SpatialState](road, rail)) {
      assert(link.initialSpatialPosition(nodes.get).contains(SpatialPosition(-46.5, -23.5)))
      assert(link.currentSpatialPosition(nodes.get) == link.initialSpatialPosition(nodes.get))
      assert(link.initialSpatialPosition(Map(101L -> origin).get).isEmpty)
    }
  }

  test("vehicles read the current node from state while retaining their departure anchor") {
    val hybrid = model.hybrid.entity.state.CarState(startTick = 0L, origin = 101L,
      actorType = model.hybrid.entity.state.enumeration.ActorTypeEnum.Car, size = 4.5)
    val mobility = model.mobility.entity.state.CarState(startTick = 0L, origin = 101L,
      actorType = model.mobility.entity.state.enumeration.ActorTypeEnum.Car, size = 4.5)

    assert(hybrid.currentSpatialPosition(nodes.get).contains(origin))
    assert(mobility.currentSpatialPosition(nodes.get).contains(origin))
    hybrid.updateCurrentNode(102L)
    mobility.updateCurrentNode(102L)
    for (car <- List[SpatialState](hybrid, mobility)) {
      assert(car.initialSpatialPosition(nodes.get).contains(origin))
      assert(car.currentSpatialPosition(nodes.get).contains(destination))
      assert(car.currentSpatialPosition(Map(101L -> origin).get).isEmpty)
    }
  }

  test("stops and programmed signals resolve the nodes that they serve") {
    import model.hybrid.entity.state.{ BusStopState, TrafficSignalState }
    import model.hybrid.entity.state.model.{ SignalMovement, SignalProgram, SignalStage }

    val stop = BusStopState(nodeId = 101L, label = "stop")
    val program = SignalProgram(stages = List(SignalStage(durationSeconds = 10)),
      movements = List(SignalMovement(origin = 1L, nodeId = 102L, incomingLinkId = 1L, outgoingLinkId = 2L)))
    val signal = TrafficSignalState(startTick = 0L, program = Some(program))

    assert(stop.initialSpatialPosition(nodes.get).contains(origin))
    assert(signal.initialSpatialPosition(nodes.get).contains(destination))
  }

  test("person state uses the first plan location and reads the latest physical node") {
    import model.hybrid.entity.state.{ PersonState, TripExecutionState }
    import model.hybrid.entity.state.plan.{ Activity, AtTick, PlanCursor, RemainingQueue, WalkLeg }

    val before = PersonState(originalPlan = List(WalkLeg(101L, 102L), Activity("work", 102L, AtTick(100L))))
    val traveling = before.copy(tripExecution = TripExecutionState.Traveling(102L, "trip", 0L))
    val atActivity = before.copy(cursor = PlanCursor(List(Activity("work", 102L, AtTick(100L))), RemainingQueue(Nil)))

    assert(before.initialSpatialPosition(nodes.get).contains(origin))
    assert(before.currentSpatialPosition(nodes.get).contains(origin))
    assert(traveling.initialSpatialPosition(nodes.get).contains(origin))
    assert(traveling.currentSpatialPosition(nodes.get).contains(destination))
    assert(atActivity.currentSpatialPosition(nodes.get).contains(destination))
    assert(before.initialSpatialPosition(Map(102L -> destination).get).isEmpty)
  }
}
