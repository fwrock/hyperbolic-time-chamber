package org.interscity.htc.core.api

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.pattern.ask
import org.apache.pekko.util.Timeout
import org.apache.pekko.http.scaladsl.model.*
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.Route
import org.interscity.htc.core.change.*
import org.interscity.htc.core.change.ChangeWire.*
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.json.JsonUtil
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.{DeserializationFeature, JsonNode, ObjectMapper}
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

object ChangeRoutes {
  private val objectCodec = org.interscity.htc.core.shared.SharedCodec.json[Map[String, Any]]("htc:object/v1")
  private val valueCodec = org.interscity.htc.core.shared.SharedCodec.json[Any]("htc:value/v1")
  private val mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
  private def response(code: StatusCode, data: Map[String, Any]): HttpResponse =
    HttpResponse(code, entity = HttpEntity(ContentTypes.`application/json`, JsonUtil.toJson(data)))
  private def result(value: ChangeWire): HttpResponse = value match {
    case Pending(id, run) => response(StatusCodes.Accepted, Map("status" -> "pending", "id" -> id, "runId" -> run))
    case Accepted(id, tick, run) => response(StatusCodes.Accepted,
      Map("status" -> "accepted", "id" -> id, "runId" -> run, "atTick" -> tick))
    case Applied(id, revision, tick, run) => response(StatusCodes.OK,
      Map("status" -> "applied", "id" -> id, "runId" -> run, "atTick" -> tick, "revision" -> revision))
    case Rejected(id, reason, run) => response(StatusCodes.Conflict,
      Map("status" -> "rejected", "id" -> id, "runId" -> run, "reason" -> reason))
    case _ => response(StatusCodes.InternalServerError, Map("error" -> "unexpected change response"))
  }
  private def fields(node: JsonNode, allowed: Set[String]): Unit =
    require(node != null && node.isObject && node.fieldNames().asScala.forall(allowed), "invalid object fields")
  private def string(node: JsonNode, key: String): String = {
    require(node.path(key).isTextual && node.path(key).asText().nonEmpty, s"'$key' must be a nonempty string")
    node.path(key).asText()
  }
  private[api] def parse(body: String): ChangeRequest = {
    val json = mapper.readTree(body)
    fields(json, Set("runId", "id", "modelId", "patch", "entity", "atTick"))
    require(json.path("patch").isObject, "patch must be an object")
    val target = Option(json.get("entity")).map { n =>
      fields(n, Set("classType", "entityId")); EntityTarget(string(n,"classType"), string(n,"entityId"))
    }
    val tick = Option(json.get("atTick")).map { n =>
      require(n.isIntegralNumber && n.canConvertToLong && n.longValue() >= 0, "atTick must be a nonnegative Long")
      n.longValue()
    }
    ChangeRequest(string(json,"runId"), string(json,"id"), string(json,"modelId"), json.get("patch").toString, target, tick)
  }

  def routes(implicit system: ActorSystem, ec: ExecutionContext): Route = {
    implicit val timeout: Timeout = Timeout(5.seconds)
    concat(
      path("api" / "v1" / "models" / "catalog") {
        get {
          complete(response(StatusCodes.OK, Map("runtimeAdapter" -> ModelBindings.active.namespace,
            "models" -> ModelBindings.active.modelModules.map(m => Map(
              "namespace" -> m.namespace, "multipleInstances" -> m.multipleInstances,
              "parameters" -> objectCodec.decode(m.parameterSchema),
              "entities" -> m.entitySchemas.view.mapValues(s => objectCodec.decode(s)).toMap,
              "resources" -> m.resourceRoles.view.mapValues(_.toVector.sorted).toMap, "bindings" -> m.bindingRoles)))))
        }
      },
      pathPrefix("api" / "v1" / "simulation") {
        concat(
          path("models") {
            get {
              ChangeRuntime(system).currentOption match {
                case None => complete(response(StatusCodes.Conflict, Map("error" -> "no prepared execution")))
                case Some(session) =>
                  complete(response(StatusCodes.OK, Map("runId" -> session.runId,
                    "models" -> session.modelDefinitions.map { m =>
                      val snapshot = session.parameters(m.id)
                      Map("id" -> m.id, "namespaces" -> m.namespaces, "revision" -> snapshot.revision,
                        "parameters" -> snapshot.values.view.mapValues(v => valueCodec.decode(v)).toMap,
                        "resources" -> m.resources, "bindings" -> m.bindings)
                    })))
              }
            }
          },
          path("changes") {
            post {
              withSizeLimit(262144) {
                entity(as[String]) { body =>
                  try {
                    val request = parse(body)
                    ChangeRuntime(system).currentOption match {
                      case Some(session) if session.runId == request.runId =>
                        onComplete((session.manager ? Submit(request)).mapTo[ChangeWire]) {
                          case scala.util.Success(value) => complete(result(value))
                          case scala.util.Failure(_) => complete(response(StatusCodes.GatewayTimeout,
                            Map("error" -> "change acknowledgement unavailable; query its id before retrying", "id" -> request.id)))
                        }
                      case _ => complete(response(StatusCodes.Conflict, Map("error" -> "unknown or stale execution")))
                    }
                  } catch { case NonFatal(e) => complete(response(StatusCodes.BadRequest, Map("error" -> e.toString))) }
                }
              }
            }
          },
          path("changes" / Segment) { id =>
            get {
              parameter("runId") { runId =>
                ChangeRuntime(system).currentOption match {
                  case Some(session) if session.runId == runId =>
                    onComplete((session.manager ? GetStatus(runId, id)).mapTo[ChangeWire]) {
                      case scala.util.Success(_: Unknown) => complete(response(StatusCodes.NotFound, Map("error" -> "unknown change id")))
                      case scala.util.Success(value) => complete(result(value))
                      case scala.util.Failure(_) => complete(response(StatusCodes.GatewayTimeout, Map("error" -> "change status unavailable")))
                    }
                  case _ => complete(response(StatusCodes.Conflict, Map("error" -> "unknown or stale execution")))
                }
              }
            }
          }
        )
      }
    )
  }
}
