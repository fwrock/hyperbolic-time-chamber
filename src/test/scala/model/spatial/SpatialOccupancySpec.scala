package org.interscity.htc.model.spatial

import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SpatialOccupancySpec extends AnyFlatSpec with Matchers {
  import SpatialTestNetwork.*
  private def move(p: SpatialPlacement, x: Double, y: Double, heading: Double = 0.0): SpatialMotionIntent =
    SpatialMotionIntent(p.entity, p.revision, Pose2(Point2(x, y), heading))

  "Spatial occupancy" should "give every pedestrian one cell and reject double occupancy without changing the state" in {
    val kernel = new SpatialOccupancy(topology)
    val p = person(1, 0.2, 0.2)
    val state = snapshot(kernel, p)
    kernel.occupiedCells(state).toOption.get.size shouldBe 1
    kernel.add(state, p) shouldBe Right(state)
    kernel.add(state, person(2, 0.8, 0.8)).left.toOption.get.reason shouldBe SpatialRejection.Occupied
    kernel.remove(state, p.entity).placements shouldBe empty
    kernel.remove(state, SpatialEntityRef("person", 99)) shouldBe state
  }

  it should "cover a vehicle's oriented dimensions rather than assigning a single cell or counting touching edges" in {
    val kernel = new SpatialOccupancy(topology)
    val horizontal = VehicleFootprint(Pose2(Point2(4, 2)), 4, 2)
    val vertical = horizontal.at(Pose2(Point2(4, 2), math.Pi / 2))
    kernel.footprintCells(horizontal).toOption.get.size shouldBe 8
    kernel.footprintCells(vertical).toOption.get.size shouldBe 8
    kernel.footprintCells(horizontal) should not be kernel.footprintCells(vertical)
    val state = snapshot(kernel, SpatialPlacement(SpatialEntityRef("car", 1), horizontal))
    kernel.add(state, person(2, 3.5, 1.5)).left.toOption.get.reason shouldBe SpatialRejection.Occupied
  }

  it should "allow a person to move several cells in one physical interval" in {
    val kernel = new SpatialOccupancy(topology)
    val p = person(1, 0.5, 0.5)
    val state = snapshot(kernel, p)
    val result = kernel.resolve(state, Vector(move(p, 6.5, 0.5)), 1)
    result.accepted shouldBe Vector(p.entity)
    result.snapshot.placements.head.footprint.pose.position shouldBe Point2(6.5, 0.5)
    result.snapshot.placements.head.revision shouldBe 1
    state.placements.head shouldBe p
  }

  it should "reject crossing a stationary occupant even when the destination cell is free" in {
    val kernel = new SpatialOccupancy(topology)
    val p = person(1, 0.5, 0.5)
    val state = snapshot(kernel, p, person(2, 2.5, 0.5))
    val result = kernel.resolve(state, Vector(move(p, 5.5, 0.5)), 1)
    result.accepted shouldBe empty
    result.rejected.head.reason shouldBe SpatialRejection.Occupied
    result.snapshot.placements shouldBe state.placements
  }

  it should "reject a vehicle tunnelling over a person between clear endpoint footprints" in {
    val kernel = new SpatialOccupancy(topology)
    val car = SpatialPlacement(SpatialEntityRef("car", 1), VehicleFootprint(Pose2(Point2(3, 2)), 2, 2))
    val state = snapshot(kernel, car, person(2, 5.5, 1.5))
    val result = kernel.resolve(state, Vector(move(car, 7, 2)), 1)
    result.accepted shouldBe empty
    result.snapshot.placements shouldBe state.placements
  }

  it should "move a convoy simultaneously without requiring an initially empty cell between its members" in {
    val kernel = new SpatialOccupancy(topology)
    val people = Vector(person(1, 0.5, 0.5), person(2, 1.5, 0.5), person(3, 2.5, 0.5))
    val state = snapshot(kernel, people*)
    val intents = people.map(p => move(p, p.footprint.pose.position.x + 1, 0.5))
    val result = kernel.resolve(state, intents, 1)
    result.accepted.size shouldBe 3
    result.snapshot.placements.map(_.footprint.pose.position.x) shouldBe Vector(1.5, 2.5, 3.5)
    kernel.occupiedCells(result.snapshot).toOption.get.size shouldBe 3
  }

  it should "resolve competition deterministically and propagate a rejected move's stationary blockage" in {
    val kernel = new SpatialOccupancy(topology)
    val a = person(1, 0.5, 0.5)
    val b = person(2, 2.5, 0.5)
    val state = snapshot(kernel, a, b)
    val intents = Vector(move(a, 1.5, 0.5), move(b, 1.5, 0.5))
    val result = kernel.resolve(state, intents, 1)
    result.accepted shouldBe Vector(a.entity)
    result shouldBe kernel.resolve(state, intents.reverse, 1)
    val adjacent = person(2, 1.5, 0.5)
    val swapping = snapshot(kernel, a, adjacent)
    val swapResult = kernel.resolve(swapping, Vector(move(a, 1.5, 0.5), move(adjacent, 0.5, 0.5)), 1)
    swapResult.accepted shouldBe empty
    swapResult.snapshot.placements shouldBe swapping.placements
  }

  it should "reject crossing trajectories and diagonal corner cutting through blocked cells" in {
    val kernel = new SpatialOccupancy(topology)
    val a = person(1, 0.5, 1.5)
    val b = person(2, 1.5, 0.5)
    val state = snapshot(kernel, a, b)
    kernel.resolve(state, Vector(move(a, 2.5, 1.5), move(b, 1.5, 2.5)), 1).accepted.size shouldBe 1
    val corner = person(1, 0.5, 0.5)
    val blocked = snapshot(kernel, corner, person(2, 1.5, 0.5), person(3, 0.5, 1.5))
    kernel.resolve(blocked, Vector(move(corner, 1.5, 1.5)), 1).accepted shouldBe empty
  }

  it should "reject stale, duplicate and unknown intents with no physical effect" in {
    val kernel = new SpatialOccupancy(topology)
    val p = person(1, 0.5, 0.5)
    val state = snapshot(kernel, p)
    val command = move(p, 1.5, 0.5)
    val after = kernel.resolve(state, Vector(command), 1).snapshot
    kernel.resolve(after, Vector(command), 2).rejected.head.reason shouldBe SpatialRejection.StaleRevision
    kernel.resolve(state, Vector(command, command), 1).rejected.head.reason shouldBe SpatialRejection.DuplicateIntent
    val unknown = command.copy(entity = SpatialEntityRef("person", 99))
    kernel.resolve(state, Vector(unknown), 1).rejected.head.reason shouldBe SpatialRejection.UnknownEntity
  }

  it should "reject leaving the network or jumping across an empty corner without toroidal wraparound" in {
    val kernel = new SpatialOccupancy(topology)
    val p = person(1, 2.5, 1.5)
    val state = snapshot(kernel, p)
    kernel.resolve(state, Vector(move(p, -0.5, 1.5)), 1).rejected.head.reason shouldBe SpatialRejection.OutsideSurface
    kernel.resolve(state, Vector(move(p, 10.5, 10.5)), 1).rejected.head.reason shouldBe SpatialRejection.OutsideSurface
    kernel.resolve(state, Vector(move(p, Double.MaxValue, 1.5)), 1).rejected.head.reason shouldBe SpatialRejection.OutsideSurface
    kernel.footprintCells(VehicleFootprint(Pose2(Point2(4, 2)), Double.MaxValue, 1)) shouldBe Left(SpatialRejection.OutsideSurface)
  }

  it should "reserve a conservative rotating envelope and keep rejected turns unchanged" in {
    val kernel = new SpatialOccupancy(rectangle(0, 0, 10, 10))
    val car = SpatialPlacement(SpatialEntityRef("car", 1), VehicleFootprint(Pose2(Point2(5, 5)), 4, 1))
    val turn = move(car, 5, 5, math.Pi / 2)
    kernel.resolve(snapshot(kernel, car), Vector(turn), 1).accepted shouldBe Vector(car.entity)
    val blocked = snapshot(kernel, car, person(2, 3.5, 3.5))
    kernel.resolve(blocked, Vector(turn), 1).accepted shouldBe empty
  }

  it should "preserve snapshot validity and population across a seeded sequence of competing moves" in {
    val kernel = new SpatialOccupancy(rectangle(0, 0, 8, 8))
    val people = (0 until 16).map(i => person(i, (i % 4) + 0.5, (i / 4) + 0.5)).toVector
    var state = snapshot(kernel, people*)
    val random = new scala.util.Random(42)
    for (tick <- 1L to 30L) {
      val intents = state.placements.map(p => move(p, random.nextInt(8) + 0.5, random.nextInt(8) + 0.5))
      val next = kernel.resolve(state, intents, tick)
      next shouldBe kernel.resolve(state, random.shuffle(intents), tick)
      next.snapshot.placements.map(_.entity).toSet shouldBe people.map(_.entity).toSet
      kernel.occupiedCells(next.snapshot).toOption.get.size shouldBe people.size
      state = next.snapshot
    }
  }
}
