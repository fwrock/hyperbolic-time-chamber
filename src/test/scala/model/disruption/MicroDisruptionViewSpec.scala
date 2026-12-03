package org.interscity.htc.model.disruption
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
class MicroDisruptionViewSpec extends AnyFlatSpec with Matchers {
  private def event = RoadDisruption("hazard",2,10,closedLanes=List(0),fromPositionMeters=50,toPositionMeters=Some(70),visibilityDistanceMeters=20)
  private def view(es: List[RoadDisruption],t: Double=2) = new MicroDisruptionView(es,2,200,t)
  "Spatial disruptions" should "use half-open temporal and spatial intervals" in {
    view(List(event),1.99).hasObstacles shouldBe false
    view(List(event),10).hasObstacles shouldBe false
    view(List(event)).barrier(0,40,35) shouldBe Some(50)
    view(List(event)).barrier(0,80,70) shouldBe None
    view(List(event)).barrier(1,40,35) shouldBe None
    view(List(event)).barrier(0,60,55) shouldBe Some(60)
  }
  it should "keep visibility separate from physical collision boundaries" in {
    val v=view(List(event))
    v.knownBarrier(0,20,15) shouldBe None
    v.barrier(0,20,15) shouldBe Some(50)
    v.blockedAhead(0,20,15,100) shouldBe false
    v.knownBarrier(0,30,25) shouldBe Some(50)
    v.visible(0,80,75) shouldBe empty
  }
  it should "refuse entry only where every lane is blocked at the same cross-section" in {
    val same=event.copy(id="other",closedLanes=List(1))
    view(List(event,same)).entryAllowed(0,200) shouldBe false
    view(List(event,same.copy(fromPositionMeters=80,toPositionMeters=Some(100)))).entryAllowed(0,200) shouldBe true
    view(List(event,same)).entryAllowed(75,200) shouldBe true
    view(List(event.copy(closeEntry=true))).entryAllowed(75,200) shouldBe false
  }
  it should "apply speed penalties only to affected lanes and bodies upstream of the zone end" in {
    val v=view(List(event.copy(closedLanes=Nil,affectedLanes=List(0),speedFactor=.5)))
    v.speedTarget(0,60,55,10,4.5,.1) shouldBe 5
    v.speedTarget(1,60,55,10,4.5,.1).isPosInfinity shouldBe true
    v.speedTarget(0,80,75,10,4.5,.1).isPosInfinity shouldBe true
    v.entryFactor(0,200) shouldBe 1
  }
}
