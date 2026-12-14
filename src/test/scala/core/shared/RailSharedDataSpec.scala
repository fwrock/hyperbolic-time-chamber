package org.interscity.htc.core.shared

import org.interscity.htc.core.entity.event.control.rollback.{EventReadJournal, RecordedRead}
import org.interscity.htc.model.rail.entity.configuration.RailStationProtestPolicy
import org.interscity.htc.model.rail.entity.event.data.SetStationRestriction
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.support.{RailSharedData, RailProtestPolicyHandler, RailStationControlHandler}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Await
import scala.concurrent.duration.*
import scala.collection.mutable

class RailSharedDataSpec extends AnyFlatSpec with Matchers {
  "Rail shared observations" should "allow delayed perception, publish effective closure and preserve recorded reads" in {
    val a = new RailTestTransport
    val b = new RailTestTransport
    val first = new SharedSession("rail-run", a, 4096)
    val second = new SharedSession("rail-run", b, 4096)
    first.start(() => (), e => throw e)
    second.start(() => (), e => throw e)
    try {
      val key = RailSharedData.protestKey(10)
      Await.result(first.publish(key, RailProtestObservation(500, 10), "link-10", 1, 10), 1.second)
      RailSharedData.observation(second, 10, 20) shouldBe None
      a.deliverTo(b)
      RailSharedData.observation(second, 10, 5) shouldBe None
      val reads = mutable.ArrayBuffer.empty[RecordedRead]
      EventReadJournal.withRecording(reads)(RailSharedData.observation(second, 10, 20)).get.count shouldBe 500
      val assignment = RailStationAssignment(101, true, List(RailServiceKey("A", "outbound")))
      var state = RailServiceManagerState(lines = List("A"), stations = List(assignment),
        registeredStations = Map("101" -> assignment),
        protestPolicies = List(RailStationProtestPolicy(101, List(1L), 100, 500, List(10L))))
      var command: Option[SetStationRestriction] = None
      val policy = new RailProtestPolicyHandler(() => state, s => state = s,
        id => RailSharedData.observation(second, id, 20), (_, c) => command = Some(c), (_, _) => ())
      policy.evaluate(20)
      val closed = RailStationControlHandler.applyCommand(RailStationControl(), command.get, true, 20)._1
      Await.result(second.publish(RailSharedData.stationKey(101), RailStationNotice(101, closed.accessAllowed,
        closed.alightingAllowed, 20), "station-101", closed.revision, 20), 1.second)
      first.get(RailSharedData.stationKey(101)) shouldBe None
      b.deliverTo(a)
      first.get(RailSharedData.stationKey(101)).get.value.accessAllowed shouldBe false
      Await.result(first.publish(key, RailProtestObservation(0, 30), "link-10", 2, 30), 1.second)
      a.deliverTo(b)
      RailSharedData.observation(second, 10, 40).get.count shouldBe 0
      EventReadJournal.withReplay(reads.toList)(RailSharedData.observation(second, 10, 20)).get.count shouldBe 500
    } finally { first.close(); second.close() }
  }
}
