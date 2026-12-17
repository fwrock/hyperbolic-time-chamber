package org.interscity.htc.model.civil

import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.behavior.epstein.EpsteinRiskFormula
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class HarOtherArrestSpec extends AnyFlatSpec with Matchers {
  private val self = CivilEntityRef(100, CivilActorClasses.civilian("hybrid"))
  private val target = self.copy(id = 90)
  private val police = CivilEntityRef(1, CivilActorClasses.police("hybrid"))
  private val assignment = HarCaptureAssignment(CivilEntityRef(10001, CivilActorClasses.ArrestTeam), 1, target)
  private val config = HarRuntimeConfig(2.3, EpsteinRiskFormula.Continuous, otherArrestPerception = true,
    individual = HarConfig(grievance = Some(0), riskAversion = Some(1), violenceThreshold = 0.2))
  private def placement(ref: CivilEntityRef, x: Double) = SpatialPlacement(SpatialEntityRef(ref.classType, ref.id), PedestrianFootprint(Pose2(Point2(x, 0))))
  private val seen = SpatialObservation(1, 3, SpatialObservationStatus.Complete, Point2(0, 0), Vector(placement(police, 1), placement(target, 2)))
  private val replies = Vector(HarCivilSignalReply(0, 3, target, HarCivilSignalStatus.Complete, Some(HarMode.Retreat), Some(2)))
  private val missions = Vector(HarPoliceMissionReply(0, 3, police, HarSampleStatus.Complete, Some(assignment)))
  "HAR other capture perception" should "require both visible assigned police and the visible HAR target, without requiring completed removal" in {
    val frame = HarRuntimeFrame.build(config, seen, replies, Some(self), missions)
    frame.arrestOtherAround shouldBe true
    frame.events.exists(e => e.kind == HarEventKind.BeingArrested || e.kind == HarEventKind.FeelingArrested) shouldBe false
    HarRuntimeFrame.build(config, seen.copy(visible = seen.visible.take(1)), replies, Some(self), missions).arrestOtherAround shouldBe false
    HarRuntimeFrame.build(config, seen.copy(visible = seen.visible.drop(1)), replies, Some(self), missions).arrestOtherAround shouldBe false
    HarRuntimeFrame.build(config, seen, Vector.empty, Some(self), missions).arrestOtherAround shouldBe false
    HarRuntimeFrame.build(config, seen, replies.map(_.copy(status = HarCivilSignalStatus.Removed)), Some(self), missions).arrestOtherAround shouldBe false
    HarRuntimeFrame.build(config, seen, replies, Some(self), missions.map(_.copy(capture = None))).arrestOtherAround shouldBe false
  }
  it should "exclude a mission targeting self and disabled perception and deduplicate visible group members" in {
    HarRuntimeFrame.build(config, seen, replies, Some(target), missions).arrestOtherAround shouldBe false
    HarRuntimeFrame.build(config.copy(otherArrestPerception = false), seen, replies, Some(self), missions).arrestOtherAround shouldBe false
    val extra = police.copy(id = 2)
    val observed = HarRuntimeFrame.observedOtherArrests(config, seen.copy(visible = seen.visible :+ placement(extra, 3)),
      replies, Some(self), missions :+ missions.head.copy(officer = extra))
    observed shouldBe Vector(assignment)
  }
  it should "let a low-net-grievance violent observer calm down and clear the belief when the assignment disappears" in {
    val initial = HarInitialization.initialize(config.individual, 100).copy(mode = HarMode.Violent)
    val first = HarCore.step(initial, HarRuntimeFrame.build(config, seen, replies, Some(self), missions)).toOption.get
    first.mode shouldBe HarMode.Peaceful
    first.beliefs.arrestOtherAround shouldBe true
    val next = HarCore.step(first, HarRuntimeFrame.build(config, seen, replies, Some(self), Vector.empty).copy(tick = 4)).toOption.get
    next.beliefs.arrestOtherAround shouldBe false
    val noEvidence = HarCore.step(initial, HarRuntimeFrame.build(config, seen, replies, Some(self), Vector.empty)).toOption.get
    noEvidence.mode shouldBe HarMode.Violent
  }
}
