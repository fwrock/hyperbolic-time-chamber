package org.interscity.htc
package model.hybrid.util

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class PedestrianDemandSpec extends AnyFlatSpec with Matchers {
  "PedestrianDemand" should "see a Person under relative and fully qualified class names" in {
    PedestrianDemand.mayWalk(Seq("hybrid.actor.Link", "hybrid.actor.Person")) shouldBe true
    PedestrianDemand.mayWalk(Seq("org.interscity.htc.model.hybrid.actor.Person")) shouldBe true
  }

  it should "not treat a car-only scenario as walking" in {
    PedestrianDemand.mayWalk(Seq("hybrid.actor.Link", "hybrid.actor.Node", "hybrid.actor.Car")) shouldBe false
  }

  it should "not match a class that merely contains Person in its name" in {
    PedestrianDemand.mayWalk(Seq("hybrid.actor.PersonLike", "hybrid.actor.NotAPerson")) shouldBe false
  }

  it should "tolerate null entries and an empty scenario" in {
    PedestrianDemand.mayWalk(Seq(null, "hybrid.actor.Car")) shouldBe false
    PedestrianDemand.mayWalk(Nil) shouldBe false
  }

  it should "build the walking graph for scenarios containing only civilian people" in {
    for (name <- List("civil.actor.Civilian", "civil.coupling.mobility.hybrid.Civilian",
      "org.interscity.htc.model.civil.coupling.mobility.hybrid.Civilian"))
      PedestrianDemand.mayWalk(List("hybrid.actor.Link", name)) shouldBe true
  }

}
