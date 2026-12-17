package org.interscity.htc.core.shared

import com.typesafe.config.ConfigFactory
import java.nio.file.{Files,Path}
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.Await
import scala.concurrent.duration.*
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.rail.entity.configuration.*
import org.interscity.htc.model.rail.entity.state.RailServiceManagerState
import org.interscity.htc.model.rail.entity.state.model.*
import org.interscity.htc.model.rail.support.*
import org.interscity.htc.model.rail.entity.event.data.SetStationRestriction

object RailMultiJvmProbe {
  def main(args: Array[String]): Unit = {
    require(args.length == 6, "usage: RailMultiJvmProbe publisher|consumer brokers topic runId output label")
    val role=args(0); val brokers=args(1); val topic=args(2); val runId=args(3)
    val output=Path.of(args(4)); val label=args(5)
    val config=ConfigFactory.parseString(s"""htc.shared-state.enabled=true
      htc.shared-state.bootstrap-servers="$brokers"
      htc.shared-state.topic="$topic"
      htc.shared-state.partitions=2
    """).withFallback(ConfigFactory.load())
    val settings=SharedSettings.from(config)
    val session=new SharedSession(runId,KafkaSharedTransport(settings),settings.maxValueBytes)
    val ready=new CountDownLatch(1)
    val failure=new AtomicReference[Throwable]()
    session.start(() => ready.countDown(), error => { failure.set(error); ready.countDown() })
    require(ready.await(30,TimeUnit.SECONDS), "shared session readiness timed out")
    require(failure.get()==null,s"shared session failed: ${failure.get()}")
    def publish[A](key:SharedKey[A],value:A,owner:String,revision:Long,tick:Long):Unit =
      Await.result(session.publish(key,value,owner,revision,tick),10.seconds)
    def waitFor[A](key:SharedKey[A])(predicate:A=>Boolean):A = {
      val deadline=System.nanoTime()+20.seconds.toNanos
      var result:Option[A]=None
      while(result.isEmpty && System.nanoTime()<deadline) {
        require(failure.get()==null,s"shared session failed: ${failure.get()}")
        result=session.get(key).map(_.value).filter(predicate)
        if(result.isEmpty) Thread.sleep(25)
      }
      result.getOrElse(throw new IllegalStateException(s"timed out waiting for ${key.name}"))
    }
    val service=RailServiceKey("A","outbound")
    try {
      val evidence:Map[String,Any]=role match {
        case "publisher" =>
          publish(RailSharedData.protestKey(201),RailProtestObservation(500,10),"link-201",1,10)
          waitFor(RailSharedData.stationKey(101))(!_.accessAllowed)
          val reduced=waitFor(RailSharedData.serviceKey(101,service))(_.conditions.capacity.contains(100))
          waitFor(RailSharedData.vehicleKey(200))(_.held)
          publish(RailSharedData.protestKey(201),RailProtestObservation(0,30),"link-201",2,30)
          waitFor(RailSharedData.stationKey(101))(_.accessAllowed)
          val restored=waitFor(RailSharedData.serviceKey(101,service))(_.conditions.capacity.isEmpty)
          waitFor(RailSharedData.vehicleKey(200))(!_.held)
          Map("closed_then_reopened"->true,"reduced_headway"->reduced.conditions.headwayTicks,
            "restored_headway"->restored.conditions.headwayTicks,"technical_stop_then_release"->true)
        case "consumer" =>
          waitFor(RailSharedData.protestKey(201))(_.count==500)
          val assignment=RailStationAssignment(101,true,List(service),List(service))
          var state=RailServiceManagerState(lines=List("A"),stations=List(assignment),registeredStations=Map("101"->assignment),
            protestPolicies=List(RailStationProtestPolicy(101,List(1L),1000,500,List(201L))))
          var command:Option[SetStationRestriction]=None
          var tick=20L
          val policy=new RailProtestPolicyHandler(() => state,s => state=s,
            id => RailSharedData.observation(session,id,tick),(_,c)=>command=Some(c),(_,_)=>())
          policy.evaluate(tick)
          val closed=RailStationControlHandler.applyCommand(RailStationControl(),command.get,true,tick)._1
          require(!closed.accessAllowed,"threshold did not close the station")
          publish(RailSharedData.stationKey(101),RailStationNotice(101,closed.accessAllowed,closed.alightingAllowed,tick),"station-101",1,tick)
          val dispatch=RailDispatchState(Map("10"->RailDispatchSchedule(1,List(
            RailServiceChange("maintenance",101,service,20,40,Some(180L),Some(100),Some(2))))))
          val reduced=RailDispatchTiming.conditions(dispatch,service,60,tick)
          publish(RailSharedData.serviceKey(101,service),RailServiceNotice(101,service,reduced,tick,Some(200L)),"station-101",1,tick)
          val holds=List(RailTechnicalHold("repair",service,20,40))
          publish(RailSharedData.vehicleKey(200),RailVehicleNotice(200,service,true,tick),"vehicle-200",1,tick)
          waitFor(RailSharedData.protestKey(201))(_.count==0)
          tick=40L;policy.evaluate(tick)
          val opened=RailStationControlHandler.applyCommand(closed,command.get,true,tick)._1
          require(opened.accessAllowed,"cleared threshold did not reopen the station")
          publish(RailSharedData.stationKey(101),RailStationNotice(101,true,true,tick),"station-101",2,tick)
          val normal=RailDispatchTiming.conditions(dispatch,service,60,tick)
          publish(RailSharedData.serviceKey(101,service),RailServiceNotice(101,service,normal,tick,Some(100L)),"station-101",2,tick)
          publish(RailSharedData.vehicleKey(200),RailVehicleNotice(200,service,false,tick),"vehicle-200",2,tick)
          val motion=RailTechnicalTiming.advance(RailVehicleMotion(30,0),holds,tick)
          require(motion.remainingTicks==10,"technical progress was lost")
          Map("closed_then_reopened"->true,"remaining_ticks_after_stop"->motion.remainingTicks,
            "arrival_tick"->RailTechnicalTiming.nextWake(motion,holds,tick).get)
        case _ => throw new IllegalArgumentException("unknown probe role")
      }
      Files.writeString(output,JsonUtil.toJson(evidence++Map("role"->role,"pid"->ProcessHandle.current().pid(),
        "run_id"->runId,"label"->label))+"\n")
    } finally session.close()
  }
}
