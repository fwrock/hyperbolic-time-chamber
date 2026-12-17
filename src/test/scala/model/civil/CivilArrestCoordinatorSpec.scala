package org.interscity.htc.model.civil

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.enumeration.CreationTypeEnum
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.support.CivilArrestCoordinator
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class CivilArrestCoordinatorSpec extends AnyFlatSpec with Matchers {
  private val citizen = CivilEntityRef(1L, CivilActorClasses.civilian("hybrid"), CreationTypeEnum.PoolDistributed)
  private val police = CivilEntityRef(2L, CivilActorClasses.police("hybrid"), CreationTypeEnum.PoolDistributed)
  private def event(ref: CivilEntityRef, data: AnyRef, seq: Long = 3L) = ActorInteractionEvent(10L, 10L, ref.id,
    ref.classType, ref.id.toString, ref.classType, data = data, actorType = ref.actorType.toString, resourceId = "civil", seq = seq)
  private def request(id: Long = 1L) = RequestCivilArrest(id, 1, PoliceVision.Neighborhood, true,
    PoliceTargetSelection.LowestId, 42, 20)
  private class Fixture {
    var state = CivilEnvironmentState(arrestsEnabled = true,
      members = Map(citizen.key -> List(CivilPresence(-1, 1, CivilStatus.Active))),
      memberRefs = Map(citizen.key -> citizen),
      policeMembers = Map(police.key -> List(CivilPresence(-1, 1))))
    val commands = mutable.Buffer.empty[(CivilEntityRef, DetainCivilian)]
    val replies = mutable.Buffer.empty[(CivilEntityRef, AnyRef)]
    val consumed = mutable.Buffer.empty[String]
    val handler = new CivilArrestCoordinator(() => state, s => state = s, () => 10L, () => 500L,
      (ref, data, _) => { replies += ref -> data; () },
      (ref, command) => { commands += ref -> command; () },
      (_, _, seq) => seq == 77L, key => { consumed += key; () }, (_, _) => ())
    def complete(id: String, accepted: Boolean = true, ref: CivilEntityRef = citizen, seq: Long = 77L): Unit =
      handler.completed(event(ref, CivilDetentionReply(id, seq, accepted,
        if (accepted) CivilArrestReason.Accepted else CivilArrestReason.WrongLocation, Some(30L))),
        CivilDetentionReply(id, seq, accepted,
          if (accepted) CivilArrestReason.Accepted else CivilArrestReason.WrongLocation, Some(30L)))
  }

  "Civil arrest coordination" should "reserve a citizen once across two competing police requests" in {
    val f = new Fixture
    val second = police.copy(id = 3)
    f.state = f.state.copy(policeMembers = f.state.policeMembers.updated(second.key, List(CivilPresence(-1, 1))))
    f.handler.requested(event(police, request()), request())
    f.handler.requested(event(second, request()), request())
    f.commands.size shouldBe 1
    f.state.pendingArrests.size shouldBe 1
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.reason shouldBe CivilArrestReason.NoTarget
    val id = f.commands.head._2.arrestId
    f.complete(id)
    f.state.custody(citizen.key).arrestId shouldBe id
    f.state.pendingArrests shouldBe empty
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.accepted shouldBe true
  }

  it should "coalesce duplicate in-flight requests and answer each distinct sequence after restoration" in {
    val f = new Fixture
    f.handler.requested(event(police, request(), 3L), request())
    f.handler.requested(event(police, request(), 4L), request())
    f.commands.size shouldBe 1
    f.replies shouldBe empty
    f.state = JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(f.state))
    val id = f.commands.head._2.arrestId
    f.complete(id, ref = citizen.copy(id = 99L))
    f.complete(id, seq = 88L)
    f.state.pendingArrests.size shouldBe 1
    f.complete(id)
    f.replies.map(_._2.asInstanceOf[CivilArrestResult].requestSeq).toList shouldBe List(3L, 4L)
    f.handler.requested(event(police, request(), 5L), request())
    f.commands.size shouldBe 1
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.accepted shouldBe true
    f.consumed.size shouldBe 1
  }

  it should "remove a rejected reservation and authenticate custody release" in {
    val f = new Fixture
    f.handler.requested(event(police, request()), request())
    val id = f.commands.head._2.arrestId
    f.complete(id, accepted = false)
    f.state.custody shouldBe empty
    f.state.pendingArrests shouldBe empty
    f.handler.requested(event(police, request(2)), request(2))
    val secondId = f.commands.last._2.arrestId
    secondId should not be id
    f.complete(secondId)
    f.handler.released(event(citizen.copy(id = 99), CivilCustodyReleased(secondId)), CivilCustodyReleased(secondId))
    f.state.custody should not be empty
    f.handler.released(event(citizen, CivilCustodyReleased(secondId)), CivilCustodyReleased(secondId))
    f.state.custody shouldBe empty
  }

  it should "answer disabled and no-target branches without creating an unresolved obligation" in {
    val f = new Fixture
    f.state = f.state.copy(arrestsEnabled = false)
    f.handler.requested(event(police, request()), request())
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.reason shouldBe CivilArrestReason.Disabled
    f.state.pendingArrests shouldBe empty
    f.state = f.state.copy(arrestsEnabled = true, members = Map.empty)
    f.handler.requested(event(police, request()), request())
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.reason shouldBe CivilArrestReason.NoTarget
    f.commands shouldBe empty
  }

  it should "respect local reach and deterministic target selection" in {
    val f = new Fixture
    val far = citizen.copy(id = 4)
    f.state = f.state.copy(members = Map(far.key -> List(CivilPresence(-1, 2, CivilStatus.Active))),
      memberRefs = Map(far.key -> far), neighborhoods = Map("1" -> CivilNodeNeighborhood(List(2L))))
    CivilArrestCoordinator.select(f.state, request(), 10L) shouldBe None
    CivilArrestCoordinator.select(f.state, request().copy(requireSameNode = false), 10L).get._1 shouldBe far
    CivilArrestCoordinator.select(f.state, request().copy(requireSameNode = false, vision = PoliceVision.CoLocated), 10L) shouldBe None
  }
  it should "select only spatially observed identities while retaining the same-node arrest policy" in {
    val far = citizen.copy(id = 9)
    val state = CivilEnvironmentState(members = Map(citizen.key -> List(CivilPresence(-1, 1, CivilStatus.Active)),
      far.key -> List(CivilPresence(-1, 2, CivilStatus.Active))), memberRefs = Map(citizen.key -> citizen, far.key -> far))
    val spatial = request().copy(visibleEntities = Some(Vector(far)), requireSameNode = false)
    CivilArrestCoordinator.select(state, spatial, 10).map(_._1) shouldBe Some(far)
    CivilArrestCoordinator.select(state, spatial.copy(requireSameNode = true), 10) shouldBe None
    CivilArrestCoordinator.select(state, spatial.copy(visibleEntities = Some(Vector.empty)), 10) shouldBe None
    CivilArrestCoordinator.select(state, request(), 10).map(_._1) shouldBe Some(citizen)
  }

  it should "reserve a Lemos confrontation, acknowledge immediately and reject another capture while the officer is busy" in {
    val f = new Fixture
    f.state = f.state.copy(members = Map(citizen.key -> List(CivilPresence(-1, 1, CivilStatus.Active,
      behavior = CivilBehaviorKind.Lemos2015))))
    val capture = request().copy(lemosCapture = true, confrontationTicks = 4)
    f.handler.requested(event(police, capture), capture)
    val (target, command) = f.commands.head
    command.confrontationTicks shouldBe 4L
    val reply = CivilDetentionReply(command.arrestId, 77, true, CivilArrestReason.Accepted, Some(34), Some(14))
    f.handler.completed(event(target, reply), reply)
    f.state.pendingArrests shouldBe empty
    f.state.policeOperations(police.key).busyUntilTick shouldBe Some(14L)
    f.state.custody(citizen.key).beganTick shouldBe 14L
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.confrontationUntilTick shouldBe Some(14L)
    f.handler.requested(event(police, capture), capture)
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.accepted shouldBe true
    val another = capture.copy(requestId = 2)
    f.handler.requested(event(police, another), another)
    f.replies.last._2.asInstanceOf[CivilArrestResult].outcome.reason shouldBe CivilArrestReason.PoliceBusy
    f.commands.size shouldBe 1
    JsonUtil.fromJson[CivilEnvironmentState](JsonUtil.toJson(f.state)).policeOperations shouldBe f.state.policeOperations
  }

}
