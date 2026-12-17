package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilNeighborhood
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CivilNeighborhoodSpec extends AnyFlatSpec with Matchers {
  private val active = CivilPresence(-1, 1L, CivilStatus.Active)

  "Civil neighborhoods" should "exclude the observer, travelers, inactive people and agents outside local vision" in {
    val state = CivilEnvironmentState(members = Map("self" -> List(active), "near" -> List(active),
      "far" -> List(active.copy(nodeId = 2)), "moving" -> List(active.copy(stationary = false)),
      "quiet" -> List(active.copy(status = CivilStatus.Inactive))))
    CivilNeighborhood.observe(state, "self", 1L, 0L).otherActiveCitizens shouldBe 1
    CivilNeighborhood.observe(state.copy(neighborhoods = Map("1" -> CivilNodeNeighborhood(List(2L)))),
      "self", 1L, 0L).otherActiveCitizens shouldBe 2
  }

  it should "ignore same-tick publications regardless of their arrival order" in {
    val initial = CivilEnvironmentState(members = Map("other" -> List(active)))
    val before = CivilNeighborhood.observe(initial, "self", 1L, 10L)
    val changed = CivilNeighborhood.updated(initial, "other", active.copy(tick = 10L, status = CivilStatus.Inactive))
    CivilNeighborhood.observe(changed, "self", 1L, 10L) shouldBe before
    CivilNeighborhood.observe(changed, "self", 1L, 11L).otherActiveCitizens shouldBe 0
  }

  it should "retain two distinct ticks and replace an agent's same-tick publication" in {
    val first = CivilNeighborhood.updated(CivilEnvironmentState(), "other", active.copy(tick = 0))
    val second = CivilNeighborhood.updated(first, "other", active.copy(tick = 1, stationary = false))
    val third = CivilNeighborhood.updated(second, "other", active.copy(tick = 1, status = CivilStatus.Inactive))
    third.members("other").map(_.tick) shouldBe List(1L, 0L)
    CivilNeighborhood.observe(third, "self", 1L, 1L).otherActiveCitizens shouldBe 1
    CivilNeighborhood.observe(third, "self", 1L, 2L).otherActiveCitizens shouldBe 0
    an[IllegalArgumentException] should be thrownBy CivilNeighborhood.updated(third, "other", active.copy(tick = 0))
  }

  it should "apply explicit local police and legitimacy schedules at their boundaries" in {
    val state = CivilEnvironmentState(legitimacy = 0.8,
      legitimacyChanges = List(CivilLegitimacyChange(10L, 0.2)),
      policeDeployments = List(CivilPoliceDeployment(1L, 2, 10L, 20L), CivilPoliceDeployment(2L, 99)))
    CivilNeighborhood.observe(state, "self", 1L, 9L).police shouldBe 0
    CivilNeighborhood.observe(state, "self", 1L, 10L).police shouldBe 2
    CivilNeighborhood.observe(state, "self", 1L, 20L).police shouldBe 0
    CivilNeighborhood.observe(state, "self", 1L, 9L).legitimacy shouldBe 0.8
    CivilNeighborhood.observe(state, "self", 1L, 10L).legitimacy shouldBe 0.2
  }

  it should "round-trip 64-bit vision nodes, publication history and police deployment state" in {
    val large = 9223372036854770000L
    val state = CivilEnvironmentState(neighborhoods = Map("1" -> CivilNodeNeighborhood(List(large))),
      policeDeployments = List(CivilPoliceDeployment(large, 2)), members = Map("other" -> List(active.copy(nodeId = large))))
    val restored = JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(state))
    restored shouldBe state
    CivilNeighborhood.observe(restored, "self", 1L, 0L).otherActiveCitizens shouldBe 1
    CivilNeighborhood.observe(restored, "self", 1L, 0L).police shouldBe 2
  }
  it should "use spatial identities across nodes without adding invisible colocated people or aggregate police" in {
    val a = CivilEntityRef(1, "civil.Civilian")
    val b = CivilEntityRef(2, "civil.Civilian")
    val officer = CivilEntityRef(3, "civil.Police")
    val state = CivilEnvironmentState(members = Map(a.key -> List(active), b.key -> List(active.copy(nodeId = 2))),
      policeMembers = Map(officer.key -> List(active.copy(nodeId = 2))),
      policeDeployments = List(CivilPoliceDeployment(1, 50)))
    val observed = CivilNeighborhood.observe(state, "self", 1, 10, Some(Vector(b, officer)))
    observed.otherActiveCitizens shouldBe 1
    observed.police shouldBe 1
    CivilNeighborhood.observe(state, "self", 1, 10, Some(Vector.empty)).otherActiveCitizens shouldBe 0
    CivilNeighborhood.observe(state, "self", 1, 10, Some(Vector.empty)).police shouldBe 0
    CivilNeighborhood.observe(state, "self", 1, 10).police shouldBe 50
  }

}
