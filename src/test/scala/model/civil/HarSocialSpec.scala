package org.interscity.htc.model.civil

import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.civil.support.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class HarSocialSpec extends AnyFlatSpec with Matchers {
  private val origin = Point2(1, 1)
  private val peer = CivilEntityRef(2, CivilActorClasses.civilian("hybrid"))
  private val officer = CivilEntityRef(3, CivilActorClasses.police("hybrid"))
  private val body = SpatialPlacement(SpatialEntityRef(peer.classType, peer.id), PedestrianFootprint(Pose2(Point2(2, 1))))
  private val seen = SpatialObservation(1, 3, SpatialObservationStatus.Complete, origin, Vector(body))
  private val fear = HarEmotionSignal("fear", HarEmotionKind.FearConfirmed, Some(officer))
  private val config = HarContagionConfig(0.5, 0.5, 0.25)
  private val reply = HarCivilSignalReply(1, 3, peer, HarCivilSignalStatus.Complete, Some(HarMode.Peaceful), Some(1),
    Some(HarSocialSignal(Point2(0, 0.25), Vector(fear), Some(0.5))))
  private val flock = HarFlockingConfig(0.25, 3, 0.5, 1, 0, 0)

  "HAR social perception" should "admit contagion at the BEN product threshold and reject weak, absent or hidden emitters" in {
    HarSocialPolicy.contagion(config, seen, Vector(reply), Set(officer.key)).map(_.kind) shouldBe Vector(HarEmotionKind.FearConfirmed)
    HarSocialPolicy.contagion(config.copy(threshold = 0.251), seen, Vector(reply), Set(officer.key)) shouldBe empty
    HarSocialPolicy.contagion(config, seen.copy(visible = Vector.empty), Vector(reply), Set(officer.key)) shouldBe empty
    HarSocialPolicy.contagion(config, seen, Vector(reply.copy(status = HarCivilSignalStatus.NotHar)), Set(officer.key)) shouldBe empty
    HarSocialPolicy.contagion(config.copy(receptivity = 0, threshold = 0), seen, Vector(reply), Set(officer.key)) shouldBe empty
    HarSocialPolicy.contagion(config, seen, Vector(reply.copy(social = None)), Set(officer.key)) shouldBe empty
  }
  it should "spread unattributed affect without inventing unknown police contacts and merge repeated presence emotions" in {
    val signals = HarSocialPolicy.contagion(config, seen, Vector(reply, reply), Set.empty)
    signals.size shouldBe 1
    signals.head.officer shouldBe None
    val c = HarConfig(grievance = Some(0), riskAversion = Some(0))
    val peaceful = HarInitialization.initialize(c, 1)
    HarCore.step(peaceful, HarFrame(3, 0, perceivedEmotions = signals)).toOption.get.mode shouldBe HarMode.Retreat
    val violent = peaceful.copy(mode = HarMode.Violent)
    val result = HarCore.step(violent, HarFrame(3, 0, perceivedEmotions = signals)).toOption.get
    result.mode shouldBe HarMode.Violent
    result.emotions.map(_.kind) shouldBe Vector(HarEmotionKind.Fear)
  }
  it should "merge direct and transmitted emotions of the same kind and cause without multiplying liking by the crowd" in {
    val h = HarInitialization.initialize(HarConfig(grievance = Some(0), neuroticism = Some(0), likingRate = 0.1), 1)
    val result = HarCore.step(h, HarFrame(3, 0, metPolice = Vector(officer),
      events = Vector(HarPoliceEvent("own", HarEventKind.SpatialIncursion, Some(officer))),
      perceivedEmotions = Vector(HarEmotionSignal("neighbor", HarEmotionKind.Fear, Some(officer))))).toOption.get
    result.emotions.size shouldBe 1
    result.policeLiking.head.value shouldBe (-0.1 +- 1e-12)
  }
  "HAR boids" should "separate, cohere and imitate confirmed neighbor velocity independently at a bounded speed" in {
    val close = HarFlockNeighbor(peer, Point2(1.25, 1), Point2(0, 0.1))
    HarSocialPolicy.flock(origin, flock, Vector(close)) shouldBe Some(Point2(0.75, 1))
    HarSocialPolicy.flock(origin, flock.copy(separationWeight = 0, cohesionWeight = 1), Vector(close)) shouldBe Some(Point2(1.25, 1))
    HarSocialPolicy.flock(origin, flock.copy(separationWeight = 0, imitationWeight = 1), Vector(close)) shouldBe Some(Point2(1, 1.25))
    HarSocialPolicy.flock(origin, flock.copy(neighborRangeMeters = 0.5), Vector(close.copy(position = Point2(2, 1)))) shouldBe None
    HarSocialPolicy.flock(origin, flock, Vector.empty) shouldBe None
  }
  it should "cancel symmetric forces deterministically and restore confirmed social inputs" in {
    val values = Vector(HarFlockNeighbor(peer, Point2(1.25, 1), Point2(0, 0)),
      HarFlockNeighbor(peer.copy(id = 3), Point2(0.75, 1), Point2(0, 0)))
    HarSocialPolicy.flock(origin, flock, values) shouldBe None
    HarSocialPolicy.flock(origin, flock, values.reverse) shouldBe None
    JsonUtil.fromJson[HarCivilSignalReply](JsonUtil.toJson(reply)) shouldBe reply
    HarSocialPolicy.neighbors(seen, Vector(reply)).head.velocity shouldBe Point2(0, 0.25)
    HarSocialPolicy.neighbors(seen.copy(visible = Vector.empty), Vector(reply)) shouldBe empty
  }
  it should "reject invalid parameters before the runtime is scheduled" in {
    an[IllegalArgumentException] should be thrownBy config.copy(charisma = Double.NaN)
    an[IllegalArgumentException] should be thrownBy flock.copy(separationWeight = 0)
    an[IllegalArgumentException] should be thrownBy flock.copy(separationMeters = 4)
    an[IllegalArgumentException] should be thrownBy flock.copy(speedMetersPerSecond = 0)
  }
}
