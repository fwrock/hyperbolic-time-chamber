package org.interscity.htc.model.disruption
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MicroEntryEstimatorSpec extends AnyFlatSpec with Matchers {
  private val slow=RoadDisruption("slow",0,100,speedFactor=.5,fromPositionMeters=50)
  private def estimate(events: List[RoadDisruption], changes: Boolean=false, lane: Int=0,
    from: Double=0, until: Double=100, queue: Double=0, exits: Set[Int]=Set(0,1),
    usable: Set[Int]=Set(0,1), speed: Double=10, initial: Double=10, clock: Double=1) =
    MicroEntryEstimator.estimate(new MicroDisruptionView(events,3,100,0),from,until,lane,
      usable,exits,changes,10,speed,initial,2,queue,2,.2,clock)

  "MICRO entry estimates" should "integrate the affected distance instead of penalizing the entire road" in {
    val cost=estimate(List(slow)).get
    cost.nominalTravelTicks shouldBe 10
    cost.estimatedTravelTicks shouldBe 15
    cost.movementFactor shouldBe 10.0/15 +- 1e-9
    estimate(List(slow),from=80).get.estimatedTravelTicks shouldBe 4
    estimate(List(slow.copy(toPositionMeters=Some(70))),from=80).get.estimatedTravelTicks shouldBe 2
  }
  it should "keep future and expired incidents out of the snapshot" in {
    estimate(List(slow.copy(beginTick=1))).get.estimatedTravelTicks shouldBe 10
    val view=new MicroDisruptionView(List(slow),2,100,100)
    MicroEntryEstimator.estimate(view,0,100,0,Set(0,1),Set(0,1),false,10,10,10,2,0,2,.2,1)
      .get.estimatedTravelTicks shouldBe 10
  }
  it should "use driver speed, departure acceleration, and the scenario clock" in {
    estimate(Nil,speed=5,initial=0).get.nominalTravelTicks shouldBe 22
    estimate(Nil,speed=12,initial=12).get.nominalTravelTicks shouldBe 9
    estimate(List(slow),clock=.5).get.estimatedTravelTicks shouldBe 30
  }
  it should "require a bypass when the selected lane is blocked" in {
    val block=slow.copy(speedFactor=1,closedLanes=List(0))
    estimate(List(block)) shouldBe None
    estimate(List(block),changes=true).get.estimatedTravelTicks shouldBe 11
    estimate(List(block),lane=1).get.estimatedTravelTicks shouldBe 10
    estimate(List(block.copy(blockPassage=true)),changes=true) shouldBe None
  }
  it should "respect connected lanes and the actual downstream lane contract" in {
    val wall=slow.copy(speedFactor=1,closedLanes=List(1),fromPositionMeters=0)
    estimate(List(wall),changes=true,usable=Set(0,1,2),exits=Set(2)) shouldBe None
    estimate(List(wall),changes=true,usable=Set(0,1,2),exits=Set(0)) shouldBe defined
    estimate(Nil,changes=false,exits=Set(1)) shouldBe None
  }
  it should "add snapshot queue discharge delay and account for a narrower bottleneck" in {
    val block=slow.copy(speedFactor=1,closedLanes=List(0))
    val empty=estimate(List(block),changes=true).get
    val busy=estimate(List(block),changes=true,queue=6).get
    busy.nominalTravelTicks shouldBe 16
    busy.estimatedTravelTicks shouldBe 23
    busy.movementFactor shouldBe empty.movementFactor
  }
  it should "select a faster reachable lane without multiplying overlapping speed penalties" in {
    val local=slow.copy(affectedLanes=List(0))
    estimate(List(local),lane=1).get.estimatedTravelTicks shouldBe 10
    estimate(List(local,local.copy(id="other"))).get.estimatedTravelTicks shouldBe 15
    estimate(List(local),changes=true).get.estimatedTravelTicks shouldBe 11
  }
}
