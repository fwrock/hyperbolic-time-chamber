package org.interscity.htc
package model.mobility.support

import model.mobility.entity.state.{BusState,BicycleState,MotorcycleState,DriverAttributes}
import model.mobility.entity.state.enumeration.ActorTypeEnum
import model.mobility.entity.event.data.link.LinkInfoData
import model.mobility.support.bus.{BusJourneyReporter,BusLinkHandler}
import model.mobility.support.bicycle.{BicycleJourneyReporter,BicycleLinkHandler}
import model.mobility.support.motorcycle.{MotorcycleJourneyReporter,MotorcycleLinkHandler}
import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class VehicleMesoBoundarySpeedSpec extends AnyFlatSpec with Matchers {
  private val linkData = LinkInfoData(100,100,1,36,1)

  "MESO bus boundary speed" should "survive a checkpoint and continue at the estimated m/s speed" in {
    var s = BusState(0,label="test",capacity=40,busStops=Map.empty,numberOfPorts=2,origin=1,destination=2,size=12)
    val reporter = new BusJourneyReporter((_,_)=>(),()=>"1",()=>0L,()=>s.journey)
    val h = new BusLinkHandler((_,_)=>(),()=>"1",()=>0L,reporter,_=>(),()=>(),(_,_)=>(),_=>(),_=>())
    h.handleEnterLink(7,linkData,s)
    val speed = s.journey.mesoBoundarySpeedMps
    speed should be > 0.0
    speed should be <= 10.0
    s = JsonUtil.fromJson[BusState](JsonUtil.toJson(s))
    h.handleLeaveLink(7,linkData,s)
    reporter.sumoArrivalSpeed shouldBe speed
  }

  "MESO bicycle boundary speed" should "carry the bicycle speed in m/s through a checkpoint" in {
    var s = BicycleState(0,origin=1,destination=2,actorType=ActorTypeEnum.Bicycle,size=2)
    val r = new BicycleJourneyReporter((_,_)=>(),()=>"1",()=>0L,()=>Some(1),()=>Some(2),()=>Some(0),()=>DriverAttributes())
    val h = new BicycleLinkHandler((_,_)=>(),()=>"1",()=>0L,r,_=>(),_=>(),()=>(),()=>true,(_,_)=>(),_=>(),()=>Some(2),_=>())
    h.handleEnterLink(7,linkData,s)
    s = JsonUtil.fromJson[BicycleState](JsonUtil.toJson(s))
    h.handleLeaveLink(7,linkData,s)
    r.sumoArrivalSpeed shouldBe model.mobility.util.MesoTrafficConfig.bicycleSpeedMps
  }

  "MESO motorcycle boundary speed" should "convert the existing MESO multiplier to m/s" in {
    var s = MotorcycleState(0,origin=1,destination=2,actorType=ActorTypeEnum.Motorcycle,size=2)
    val r = new MotorcycleJourneyReporter((_,_)=>(),()=>"1",()=>0L,()=>Some(1),()=>Some(2),()=>Some(0),()=>DriverAttributes())
    val h = new MotorcycleLinkHandler((_,_)=>(),()=>"1",()=>0L,r,_=>(),_=>(),()=>(),()=>true,(_,_)=>(),_=>(),()=>Some(2),_=>())
    h.handleEnterLink(7,linkData,s)
    val expected = model.mobility.util.SpeedUtil.linkEntryDensitySpeed(100,100,1,36,1)*1.2/3.6
    s = JsonUtil.fromJson[MotorcycleState](JsonUtil.toJson(s))
    h.handleLeaveLink(7,linkData,s)
    r.sumoArrivalSpeed shouldBe expected
  }
}
