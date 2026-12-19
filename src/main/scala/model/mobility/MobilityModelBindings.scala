package org.interscity.htc
package model.mobility

import com.fasterxml.jackson.databind.module.SimpleModule
import core.entity.configuration.ActorDataSource
import core.entity.event.control.load.ScenarioLoadError
import core.modelbinding.{ CorridorParameters, InitialWorkloadEstimator, LinkFlowRecord, ModelBindings }
import core.types.Tick
import model.mobility.entity.event.data.{ GlobalTickEvent, VehicleLinkFlowData }
import model.mobility.entity.state.model.SubRoutePair
import model.mobility.decision.MobilityScenarioPreflight
import model.mobility.util.AccountedRoutingConfig
import model.mobility.util.SubRoutePairKeys

import scala.concurrent.{ ExecutionContext, Future }

object MobilityModelBindings extends ModelBindings {
  val namespace = "mobility"

  override lazy val modelModules = model.configuration.BuiltinModelModules.forRuntime(
    resource => model.mobility.util.CityMapUtil.prepareGlobalResource(resource.path))

  override val actorClassAliases: Map[String, String] =
    Map(model.civil.CivilActorClasses.CivilianAlias -> model.civil.CivilActorClasses.civilian(namespace),
      model.civil.CivilActorClasses.PoliceAlias -> model.civil.CivilActorClasses.police(namespace))

  val fractionalClockActorClassTypes: Set[String] =
    Set("mobility.actor.Car", "mobility.actor.Link", "mobility.actor.Node", "mobility.actor.TrafficSignal")


  override def localDemandEstimator(windowTicks: Long, microFactor: Double,
    corridor: Option[CorridorParameters]): InitialWorkloadEstimator = {
    import entity.state.{ LinkState, PersonState }
    import entity.state.plan.{ Activity, AtTick }

    new model.LocalTripDemand(windowTicks, microFactor, (demand, id, state) => state match {
      case person: PersonState =>
        demand.observeActivities(person.originalPlan.iterator.collect { case activity: Activity =>
          val departure = activity.endTime match {
            case AtTick(tick) => Some(tick)
            case _ => None
          }
          activity.nodeId -> departure
        })
      case link: LinkState if link.from != link.to =>
        demand.observeRoad(id, link.from, link.to, link.isMicroMode)
      case _ => ()
    }, corridor)
  }

  def globalTick(tick: Tick): AnyRef = GlobalTickEvent(tick = tick)

  override def degreeEstimator(incomingFactor: Double, outgoingFactor: Double): InitialWorkloadEstimator =
    new model.RoadDegree(incomingFactor, outgoingFactor, {
      case road: entity.state.LinkState => Some(road.from -> road.to)
      case _ => None
    })

  def accountedRoutingActorClassType: String = AccountedRoutingConfig.ActorClassType
  def accountedRoutingEnabled: Boolean = AccountedRoutingConfig.enabled
  def accountedRoutingWorkerIds: Vector[Long] = AccountedRoutingConfig.workerIds

  def registerJsonKeys(module: SimpleModule): Unit =
    module.addKeyDeserializer(classOf[SubRoutePair], new SubRoutePairKeys.Deserializer)

  def isPersonSource(source: ActorDataSource): Boolean = MobilityScenarioPreflight.isPersonSource(source)

  def validatePreflight(personSources: List[ActorDataSource])(implicit ec: ExecutionContext): Future[Either[ScenarioLoadError, Unit]] =
    MobilityScenarioPreflight
      .validate(personSources, MobilityScenarioPreflight.currentValidationContext())
      .map(_.left.map(e => ScenarioLoadError(e.message)))

  def linkFlow(data: Any): Option[LinkFlowRecord] = data match {
    case f: VehicleLinkFlowData =>
      Some(LinkFlowRecord(f.linkId, f.eventType, f.vehicleId, f.actorType, f.actorCreationType, f.vehicleCountOnLink))
    case _ => None
  }
}
