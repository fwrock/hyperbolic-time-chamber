package org.interscity.htc.model.civil.support

import java.nio.file.{Files, Path}
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.civil.entity.state.CivilConfig
import org.interscity.htc.model.spatial.walking.SpatialTopologyResources

final case class CivilPreparationLeg(linkId: Long, nodeId: Long)
final case class CivilPreparationRoute(origin: Long, destination: Long, legs: Vector[CivilPreparationLeg], hold: Boolean)
final case class CivilPreparationPerson(id: Long, config: CivilConfig, hasFixedPrivateVehicleLeg: Boolean = false,
  routes: Vector[CivilPreparationRoute] = Vector.empty, contentJson: Option[String] = None)
final case class CivilPreparationInput(people: Vector[CivilPreparationPerson], topologyPath: Option[String] = None,
  namespace: String = "hybrid")

/** Offline preparation check; does not initialize actors or a Time Manager. */
object CivilPreparationCheck {
  def main(args: Array[String]): Unit = {
    require(args.length == 1, "Usage: CivilPreparationCheck request.json")
    val input = JsonUtil.fromJson[CivilPreparationInput](Files.readString(Path.of(args(0))))
    require(Set("hybrid", "mobility")(input.namespace), "unknown mobility namespace")
    val topology = input.topologyPath.map { path =>
      JsonUtil.fromJson[org.interscity.htc.model.spatial.SpatialTopologyDefinition](Files.readString(Path.of(path)))
    }.map(d => SpatialTopologyResources.prepare("preparation", d))
    var routes = 0
    input.people.foreach { person =>
      person.contentJson.foreach { json =>
        val nonempty = if (input.namespace == "hybrid")
          JsonUtil.fromJson[org.interscity.htc.model.hybrid.entity.state.PersonState](json).originalPlan.nonEmpty
        else JsonUtil.fromJson[org.interscity.htc.model.mobility.entity.state.PersonState](json).originalPlan.nonEmpty
        require(nonempty, s"person ${person.id}: empty native plan")
      }
      person.config.validatePlan(person.hasFixedPrivateVehicleLeg)
      org.interscity.htc.model.civil.entity.state.CivilState(person.config).initialized(person.id)
      person.config.spatialWalking.foreach { config =>
        val prepared = topology.getOrElse(throw new IllegalArgumentException("physical preparation requires topologyPath"))
        require(prepared.sha256 == config.topology.topologySha256, "physical preparation topology hash differs")
        person.routes.foreach { route =>
          val result = CivilSpatialWalking.route(prepared.topology, config, route.origin, route.destination,
            route.legs.map(l => (l.linkId, l.nodeId)), None, route.hold, person.id)
          require(result.nonEmpty, s"person ${person.id}: no physical route ${route.origin}->${route.destination}")
          routes += 1
        }
      }
    }
    println(JsonUtil.toJson(Map("validatedPeople" -> input.people.size, "validatedPhysicalRoutes" -> routes)))
  }
}
