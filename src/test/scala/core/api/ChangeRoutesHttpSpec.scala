package org.interscity.htc.core.api

import org.apache.pekko.actor.{Actor, ActorSystem, ExtendedActorSystem, Props}
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.http.scaladsl.model.*
import org.apache.pekko.http.scaladsl.unmarshalling.Unmarshal
import org.apache.pekko.testkit.TestProbe
import org.interscity.htc.core.change.*
import org.interscity.htc.core.change.ChangeWire.*
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.scenario.ScenarioConfiguration
import org.interscity.htc.model.hybrid.util.MesoTrafficConfig
import com.fasterxml.jackson.databind.ObjectMapper
import com.typesafe.config.ConfigFactory
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.Await
import scala.concurrent.duration.*

class ChangeRoutesHttpSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("ChangeRoutesHttpSpec", ConfigFactory.parseString(
    "pekko.actor.provider=local").withFallback(ConfigFactory.load()))
  import system.dispatcher
  private val mapper = new ObjectMapper()
  private val owner = TestProbe()
  private val completed = TestProbe()
  private val run = "http-model-changes"
  private val scenarioJson = """{"format":"htc.simulation","scenario":{"name":"http"},
    "clock":{"duration":100,"startRealTime":"2025-01-01T00:00:00.000"},"random":{"seed":42},
    "resources":{"actorsDataSources":[]},"models":[{"id":"transport","namespaces":["mobility"]},{"id":"society","namespaces":["civil"]}]}"""
  private val sim = ScenarioConfiguration.decode(scenarioJson)
  SimulatorSettingsRegistry.installScenario(ConfigFactory.parseString("htc.civil.enabled=true\nhtc.civil.destination-node-id=123\nhtc.civil.road-coupling.enabled=true"))
  private val address = system.asInstanceOf[ExtendedActorSystem].provider.getDefaultAddress
  private val manager = system.actorOf(ChangeManager.props(run, ModelBindings.active.changeModels(sim), Set(address), owner.ref, false))
  owner.expectMsg(10.seconds, ChangeManager.Prepared(run))
  private case object ExecuteScheduled
  private val scheduler = system.actorOf(Props(new Actor {
    private var command: Option[(String, Long)] = None
    def receive: Receive = {
      case BindScheduler(`run`) => sender() ! SchedulerBound(run)
      case Schedule(`run`, id, tick) => command = Some(id -> tick); sender() ! Scheduled(id)
      case ExecuteScheduled => command.foreach((id,tick) => manager ! Execute(run,id,tick))
      case message: Complete => completed.ref ! message
    }
  }))
  owner.send(manager, ChangeManager.AttachScheduler(scheduler))
  private val binding = Await.result(Http().newServerAt("127.0.0.1", 0).bind(org.apache.pekko.http.scaladsl.server.Directives.concat(ChangeRoutes.routes,SettingsRoutes.routes,SimulationRoutes.routes)), 10.seconds)
  private val base = s"http://127.0.0.1:${binding.localAddress.getPort}/api/v1"
  override def afterAll(): Unit = {
    Await.result(binding.unbind(), 10.seconds); Await.result(system.terminate(), 10.seconds)
    SimulatorSettingsRegistry.installScenario(ConfigFactory.empty())
    ApiConfigRegistry.clear()
  }
  private def call(method: HttpMethod, path: String, body: String = ""): (Int, String) = {
    val response = Await.result(Http().singleRequest(HttpRequest(method, base + path,
      entity = HttpEntity(ContentTypes.`application/json`, body))), 10.seconds)
    response.status.intValue -> Await.result(Unmarshal(response.entity).to[String], 10.seconds)
  }
  private def body(id: String, speed: Double, tick: Option[Long] = None): String =
    s"""{"runId":"$run","id":"$id","modelId":"transport","patch":{"htc.mobility.meso.bicycle-speed-mps":$speed}${tick.map(t => s",\"atTick\":$t").getOrElse("")}}"""

  "Change API" should "expose model contracts and snapshots with the execution id" in {
    val (catalogCode, catalog) = call(HttpMethods.GET, "/models/catalog")
    catalogCode shouldBe 200
    ScenarioConfiguration.decode(scenarioJson).name shouldBe "http"
    SimulatorSettingsRegistry.effective.getBoolean("htc.civil.road-coupling.enabled") shouldBe false
    call(HttpMethods.PUT, "/settings/htc.civil.enabled", "true")._1 shouldBe 400
    org.interscity.htc.model.civil.entity.state.CivilConfig.fromConfig(SimulatorSettingsRegistry.effective).enabled shouldBe false
    SimulatorSettingsRegistry.effective.getIsNull("htc.civil.destination-node-id") shouldBe true
    SimulatorSettingsRegistry.validateOverride("htc.civil.enabled", "true").get should include("ChangeManager")
    an[IllegalArgumentException] should be thrownBy SimulatorSettingsRegistry.set("htc.civil.enabled", "true")
    catalog should include("x-htc-runtime-editable")
    val (snapshotCode, snapshot) = call(HttpMethods.GET, "/simulation/models")
    snapshotCode shouldBe 200
    mapper.readTree(snapshot).path("runId").asText() shouldBe run
    mapper.readTree(snapshot).path("models").get(0).path("id").asText() shouldBe "transport"
  }
  it should "accept a preparation request with the current scenario and execution documents" in {
    val request = mapper.createObjectNode()
    val scenario = mapper.readTree(scenarioJson).asInstanceOf[com.fasterxml.jackson.databind.node.ObjectNode]
    scenario.put("executionSettingsFile", "simulation.settings.json")
    request.set[com.fasterxml.jackson.databind.JsonNode]("simulation",scenario)
    request.set[com.fasterxml.jackson.databind.JsonNode]("executionSettings",mapper.readTree("""{
      "format":"htc.simulation-settings", "synchronization":{"parameters":{"htc.time-manager.total-instances":3}}
    }"""))
    call(HttpMethods.PUT,"/simulation/config",request.toString)._1 shouldBe 200
    ApiConfigRegistry.get.get.executionSettings("htc.time-manager.total-instances") shouldBe 3L
    call(HttpMethods.PUT,"/simulation/config",scenarioJson)._1 shouldBe 400
    ApiConfigRegistry.clear()
  }
  it should "apply a validated global change, expose its result, and make the live model reader see it" in {
    call(HttpMethods.POST, "/simulation/changes", body("speed", 7.75))._1 shouldBe 202
    owner.awaitAssert {
      call(HttpMethods.GET, s"/simulation/changes/speed?runId=$run")._1 shouldBe 200
      MesoTrafficConfig.bicycleSpeedMps(system) shouldBe 7.75
    }
    val replay = call(HttpMethods.POST, "/simulation/changes", body("speed",7.75))
    replay._1 shouldBe 200
    mapper.readTree(replay._2).path("revision").asLong() shouldBe 1L
    call(HttpMethods.POST, "/simulation/changes", body("speed",8))._1 shouldBe 409
  }
  it should "keep scheduled requests accepted until the scheduler releases their tick" in {
    call(HttpMethods.POST, "/simulation/changes", body("scheduled",8.25,Some(20)))._1 shouldBe 202
    call(HttpMethods.GET, s"/simulation/changes/scheduled?runId=$run")._1 shouldBe 202
    MesoTrafficConfig.bicycleSpeedMps(system) shouldBe 7.75
    scheduler ! ExecuteScheduled
    completed.expectMsg(Complete(run,"scheduled",None))
    call(HttpMethods.GET, s"/simulation/changes/scheduled?runId=$run")._1 shouldBe 200
    MesoTrafficConfig.bicycleSpeedMps(system) shouldBe 8.25
  }
  it should "reject malformed input, immutable parameters and stale executions without applying them" in {
    for (json <- List(body("bad",0), body("bad",9).replace("http-model-changes","stale"))) {
      call(HttpMethods.POST, "/simulation/changes", json)._1 shouldBe 409
    }
    val immutable = body("immutable",9).replace("htc.mobility.meso.bicycle-speed-mps","htc.mobility.meso.entry-density")
    call(HttpMethods.POST, "/simulation/changes", immutable)._1 shouldBe 409
    for (json <- List(body("bad",9) + " {}", body("bad",9).replace("\"patch\"", "\"typo\""),
      body("bad",9).replace("\"id\":\"bad\"", "\"id\":1"), body("bad",9,Some(1)).replace("\"atTick\":1", "\"atTick\":1.5"))) {
      call(HttpMethods.POST, "/simulation/changes", json)._1 shouldBe 400
    }
    call(HttpMethods.GET, s"/simulation/changes/missing?runId=$run")._1 shouldBe 404
    call(HttpMethods.GET, "/simulation/changes/missing?runId=old")._1 shouldBe 409
    MesoTrafficConfig.bicycleSpeedMps(system) shouldBe 8.25
  }
}
