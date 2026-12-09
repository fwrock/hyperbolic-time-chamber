package org.interscity.htc
package model.mobility.support.car

import model.mobility.entity.event.data.link.LinkInfoData
import model.mobility.entity.state.{CarState, DriverAttributes}
import model.mobility.entity.state.enumeration.{ActorTypeEnum, MovableStatusEnum}
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class MesoBoundarySpeedSpec extends AnyFlatSpec with Matchers {
  private class Trip {
    var tick = 0L
    var state = CarState(0,origin=1,destination=3,actorType=ActorTypeEnum.Car,size=4.5)
    state.status = MovableStatusEnum.Waiting
    state.bestRoute = Some(mutable.Queue(8L -> 3L))
    var entered: Option[Long] = None
    var next: Option[Long] = None
    var releases = 0
    val reports = mutable.Buffer.empty[(String,Map[String,Any])]
    val reporter = new CarJourneyReporter((d,l)=>reports += l->d,()=>"42",()=>tick,
      ()=>Some(1),()=>Some(3),()=>Some(0),()=>DriverAttributes(),()=>state.journey)
    val handler = new CarLinkHandler((d,l)=>reports += l->d,()=>"42",()=>tick,reporter,
      n=>next=n,(_,_)=>(),_=>(),_=>(),_=>(),t=>entered=t,()=>entered,_=>(),()=>Some(3),
      onEntryAcceptedFn=()=>releases+=1)
    def enter(origin: Boolean=false): Unit = {
      handler.handleEnterLink(7,LinkInfoData(if (origin) 0 else 100,100,1,36,1,mesoOriginAtEnd=origin),state)
    }
    def leave(wait: Double=0, origin: Boolean=false): Unit = {
      tick = next.get + wait.toLong
      handler.handleLeaveLink(7,LinkInfoData(if (origin) 0 else 100,100,0,36,1,
        mesoExitWaitSeconds=wait,mesoOriginAtEnd=origin),state)
    }
  }

  "MESO boundary speed" should "survive checkpoints and retain the entry density estimate on a free passage" in {
    val t = new Trip
    t.state.journey.sumoArrivalSpeed = 25.0 // preceding MICRO speed must not override MESO density
    t.state.journey.lastMicroLane = Some(2)
    t.state.journey.boundaryRemainderSeconds = .05
    t.enter()
    val expected = model.mobility.util.SpeedUtil.linkEntryDensitySpeed(100,100,1,36,1)/3.6
    t.state.journey.mesoBoundarySpeedMps shouldBe expected
    t.state.journey.lastMicroLane shouldBe None
    t.state.journey.boundaryRemainderSeconds shouldBe 0.0
    t.state = JsonUtil.fromJson[CarState](JsonUtil.toJson(t.state))
    t.leave()
    t.reporter.sumoArrivalSpeed shouldBe expected
    t.releases shouldBe 1
    t.state.distance shouldBe 100.0
  }

  it should "restart from rest after an exit queue or an origin-end injection" in {
    val queued = new Trip
    queued.enter(); queued.leave(wait=3)
    queued.reporter.sumoArrivalSpeed shouldBe 0.0
    val origin = new Trip
    origin.enter(origin=true); origin.leave(origin=true)
    origin.reporter.sumoArrivalSpeed shouldBe 0.0
    origin.state.distance shouldBe 0.0
  }

  it should "convert fractional runtime ticks to seconds when reporting a MESO traversal" in {
    val t = new Trip
    t.state.journey.secondsPerTick = .1
    t.enter()
    t.next.get should be >= 100L
    t.leave()
    t.reporter.sumoArrivalSpeed should be > 0.0
    t.reports.find(_._1 == "enter_link").get._2("travel_time").asInstanceOf[Double] should be >= 10.0
  }

  it should "release no retained footprint for a stale admission" in {
    val t = new Trip
    t.state.status = MovableStatusEnum.Finished
    t.enter()
    t.releases shouldBe 0
    t.state.journey.mesoBoundarySpeedMps shouldBe 0.0
  }
}
