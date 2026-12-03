package org.interscity.htc
package model.mobility.micro.strategy
import model.mobility.entity.state.model.*
import org.interscity.htc.model.disruption.RoadDisruption
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable
class MicroDisruptionPhysicsSpec extends AnyFlatSpec with Matchers {
  private val hazard=RoadDisruption("obstacle",1,20,closedLanes=List(0),fromPositionMeters=60,toPositionMeters=Some(80))
  private def car(id: Long,pos: Double,velocity: Double=5) = VehicleInLane(id,"mobility.actor.Car",pos,velocity,0,5)
  private def step(lanes: mutable.Map[Int,mutable.Queue[VehicleInLane]],tick: Long,
    events: List[RoadDisruption]=List(hazard),model: LaneChangingModel=LaneChangingModel.Disabled,
    changed: (Long,Int,Int,String)=>Unit=(_,_,_,_)=>(), emergency: (Long,Double)=>Unit=(_,_)=>()) =
    DefaultMicroSimulationStrategy().executeSubTick(lanes,0,tick,200,36,.1,10,mutable.Map.empty,
      laneChanging=LaneChangingConfig(model=model),laneChangedFn=changed,disruptions=events,emergencyFn=emergency)
  "MICRO obstacles" should "stop upstream vehicles without stopping downstream traffic or creating phantom vehicles" in {
    val q=mutable.Queue(car(1,100),car(2,10),car(3,0))
    val lanes=mutable.Map(0->q)
    for(t <- 1L to 19L) {
      step(lanes,t)
      q.find(_.actorId==2).get.position should be <= 58.0
      q.find(_.actorId==3).get.position should be <= q.find(_.actorId==2).get.rearPosition-2+1e-8
      q.map(_.actorId).forall(_ > 0) shouldBe true
    }
    q.exists(_.actorId==1) shouldBe false
    q.find(_.actorId==2).get.velocity shouldBe 0.0 +- .01
    for(t <- 20L to 60L if q.nonEmpty) step(lanes,t)
    q shouldBe empty
  }
  it should "stop an overlapping vehicle in place and report emergency braking when a hazard appears" in {
    val q=mutable.Queue(car(1,65,10)); val lanes=mutable.Map(0->q)
    step(lanes,1) // Activation at tick 1 must not change travel during (0,1].
    val at=q.head.position
    var emergencies=0
    step(lanes,2,emergency=(_,_)=>emergencies+=1)
    q.head.position shouldBe at
    q.head.velocity shouldBe 0
    emergencies shouldBe 1
    step(lanes,3)
    q.head.position shouldBe at
  }
  for(model <- List(LaneChangingModel.Mobil,LaneChangingModel.Lc2013)) {
    it should s"avoid a blocked lane safely using $model" in {
      val lanes=mutable.Map(0->mutable.Queue(car(1,10)),1->mutable.Queue.empty[VehicleInLane])
      val changes=mutable.Buffer.empty[String]
      step(lanes,2,model=model,changed=(_,_,_,reason)=>{changes+=reason;()})
      lanes(0) shouldBe empty
      lanes(1).map(_.actorId).toList shouldBe List(1L)
      changes.toList shouldBe List("disruption_avoidance")
    }
    it should s"reject an unsafe lateral escape using $model" in {
      val lanes=mutable.Map(0->mutable.Queue(car(1,65)),1->mutable.Queue(car(2,65)))
      step(lanes,2,model=model)
      lanes(0).head.actorId shouldBe 1
      lanes(0).head.position shouldBe 65
    }
    it should s"permit a safe lateral escape from an overlapping hazard using $model" in {
      val lanes=mutable.Map(0->mutable.Queue(car(1,65)),1->mutable.Queue.empty[VehicleInLane])
      step(lanes,2,model=model)
      lanes(0) shouldBe empty
      lanes(1).head.position should be > 65.0
    }
  }
  it should "apply lane speed penalties with bounded braking and leave the other lane free" in {
    val slow=hazard.copy(closedLanes=Nil,speedFactor=.3,affectedLanes=List(0),fromPositionMeters=0,toPositionMeters=Some(180))
    val lanes=mutable.Map(0->mutable.Queue(car(1,10,10)),1->mutable.Queue(car(2,10,10)))
    for(t <- 2L to 6L) {
      val before=lanes(0).head.velocity
      step(lanes,t,List(slow))
      lanes(0).head.velocity should be >= before-4.5-1e-8
    }
    lanes(0).head.velocity shouldBe 3.0 +- .01
    lanes(1).head.velocity shouldBe 10.0 +- .01
  }
  it should "keep the physical barrier even when it becomes visible too late to brake normally" in {
    val lanes=mutable.Map(0->mutable.Queue(car(1,55,10)))
    var emergency=false
    step(lanes,2,List(hazard.copy(visibilityDistanceMeters=0)),emergency=(_,_)=>emergency=true)
    lanes(0).head.position should be <= 58.0
    emergency shouldBe true
  }
}
