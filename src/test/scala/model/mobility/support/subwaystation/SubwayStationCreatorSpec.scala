package org.interscity.htc
package model.mobility.support.subwaystation

import core.entity.actor.ShardActorId
import model.mobility.entity.state.SubwayStationState
import model.mobility.entity.state.model.{SubwayInformation, SubwayLineInformation, SubwayRouteEntry, SubwayStationNode}

import org.interscity.htc.core.util.json.JsonUtil
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

/** Covers the Time-Warp dynamic-actor-spawn fix's prepare/spawn split (see
  * `docs/KNOWN_GAPS.md`'s dynamic-actor-spawn entry): `prepareSubway` must never touch the
  * irrevocable `spawnDynamicActorFn`, `spawnPreparedSubway` must call it with exactly the JSON
  * `prepareSubway` produced, `prepareSubway` must still fail the same way as the old
  * `createSubway` did on an empty route, and `prepareSubwaysFrom` must dequeue+prepare without
  * ever spawning.
  */
class SubwayStationCreatorSpec extends AnyFlatSpec with Matchers {

  private def subwayInfo(actorId: Long = 42L, line: String = "line-1"): SubwayInformation =
    SubwayInformation(
      line = line,
      actorId = actorId,
      capacity = 200,
      numberOfPorts = 4,
      velocity = 20.0,
      stopTime = 30L
    )

  private def stateWithRoute(line: String = "line-1"): SubwayStationState =
    SubwayStationState(
      startTick = 0L,
      name = "station-1",
      nodeId = 1L,
      terminal = false,
      garage = true,
      lines = mutable.Map(line -> SubwayLineInformation(interval = 100L)),
      subways = mutable.Map(line -> mutable.Queue(subwayInfo(line = line))),
      linesRoute = mutable.Map(
        line -> mutable.Queue(
          SubwayRouteEntry(stationNode = SubwayStationNode(stationId = 1L, nodeId = 10L), railLinkId = 1000L),
          SubwayRouteEntry(stationNode = SubwayStationNode(stationId = 2L, nodeId = 20L), railLinkId = 1001L)
        )
      )
    )

  private def stateWithoutRoute(line: String = "line-1"): SubwayStationState =
    SubwayStationState(
      startTick = 0L,
      name = "station-1",
      nodeId = 1L,
      terminal = false,
      garage = true,
      lines = mutable.Map(line -> SubwayLineInformation(interval = 100L)),
      subways = mutable.Map(line -> mutable.Queue(subwayInfo(line = line))),
      linesRoute = mutable.Map.empty
    )

  private def newCreator(
    state:      SubwayStationState,
    spawnCalls: mutable.ListBuffer[(String, Long, String)],
    deps:       mutable.Map[String, ShardActorId] = mutable.Map.empty,
    tick:       Long = 100L
  ): SubwayStationCreator =
    new SubwayStationCreator(
      getStateFn          = () => state,
      entityIdFn          = () => "station-1",
      currentTickFn       = () => tick,
      reportFn            = (_, _) => (),
      spawnDynamicActorFn = (ct, eid, sd) => spawnCalls += ((ct, eid, sd)),
      addDependencyFn     = (id, ref) => deps(id) = ref,
      logWarnFn           = _ => (),
      logDebugFn          = _ => (),
      logErrorFn          = _ => ()
    )

  "prepareSubway" should "never call the spawn lambda" in {
    val state      = stateWithRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)

    val json = creator.prepareSubway(subwayInfo(), "line-1", startTick = 200L)

    json should not be empty
    spawnCalls shouldBe empty
  }

  it should "throw IllegalStateException when no route is available, exactly as the old createSubway did" in {
    val state      = stateWithoutRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)

    an[IllegalStateException] should be thrownBy creator.prepareSubway(subwayInfo(), "line-1", startTick = 200L)
    spawnCalls shouldBe empty
  }

  "spawnPreparedSubway" should "call the spawn lambda with exactly the JSON prepareSubway produced" in {
    val state      = stateWithRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)
    val subway     = subwayInfo(actorId = 7L)

    val json = creator.prepareSubway(subway, "line-1", startTick = 200L)
    creator.spawnPreparedSubway(subway, json)

    spawnCalls should have size 1
    val (classType, entityId, stateData) = spawnCalls.head
    classType shouldBe "mobility.actor.Subway"
    entityId shouldBe 7L
    stateData shouldBe json
  }

  "prepareSubwaysFrom" should "dequeue and prepare a subway per line without ever spawning" in {
    val state      = stateWithRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)

    val prepared = creator.prepareSubwaysFrom(state.lines)

    prepared should have size 1
    prepared.head.subway.actorId shouldBe 42L
    prepared.head.stateJson should not be empty
    spawnCalls shouldBe empty
    state.subways("line-1") shouldBe empty
  }

  it should "re-enqueue the subway and leave it unprepared when the route is missing" in {
    val state      = stateWithoutRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)

    val prepared = creator.prepareSubwaysFrom(state.lines)

    prepared shouldBe empty
    spawnCalls shouldBe empty
    state.subways("line-1") should have size 1
  }

  "createSubway (via createSubwayFrom)" should "still spawn immediately (non-Time-Warp path), unchanged" in {
    val state      = stateWithRoute()
    val spawnCalls = mutable.ListBuffer.empty[(String, Long, String)]
    val creator    = newCreator(state, spawnCalls)

    val spawned = creator.createSubwayFrom(state.lines)

    spawned shouldBe 1
    spawnCalls should have size 1
    spawnCalls.head._2 shouldBe 42L
  }
  "birth preparation" should "derive the destination from route order rather than station-map iteration" in {
    val state = stateWithRoute()
    state.linesRoute("line-1") = mutable.Queue(
      SubwayRouteEntry(SubwayStationNode(3L, 10L), 1000L),
      SubwayRouteEntry(SubwayStationNode(1L, 20L), 1001L))
    val creator = newCreator(state, mutable.ListBuffer.empty)
    val json = creator.prepareSubway(subwayInfo(), "line-1", startTick = 200L)
    JsonUtil.convertValue[model.mobility.entity.state.SubwayState](json).destination shouldBe 20L
  }
  it should "prepare simultaneous lines in stable order across map representations" in {
    val a = stateWithRoute("line-a")
    val z = stateWithRoute("line-z")
    val state = a.copy(lines = mutable.LinkedHashMap("line-z" -> z.lines("line-z"), "line-a" -> a.lines("line-a")),
      subways = mutable.Map("line-z" -> z.subways("line-z"), "line-a" -> a.subways("line-a")),
      linesRoute = mutable.Map("line-z" -> z.linesRoute("line-z"), "line-a" -> a.linesRoute("line-a")))
    newCreator(state, mutable.ListBuffer.empty).prepareSubwaysFrom(state.lines).map(_.line) shouldBe Seq("line-a", "line-z")
  }

  "Managed dispatch" should "create at the actual departure tick with reduced capacity, restore it later and seed technical plans" in {
    import org.interscity.htc.model.rail.entity.state.model.*
    import org.interscity.htc.model.rail.entity.configuration.RailTechnicalHold
    val key = RailServiceKey("line-1", "outbound")
    val technical = RailTechnicalHold("repair", key, 50, 80)
    val station = stateWithRoute().copy(railBinding = Some(RailStationBinding(10,
      List(RailStationService(key, 10, dispatch = true)))),
      railDispatch = RailDispatchState(Map("10" -> RailDispatchSchedule(1, holds = List(technical)))),
      subways = mutable.Map("line-1" -> mutable.Queue(subwayInfo(41), subwayInfo(42))))
    val spawned = mutable.ListBuffer.empty[(String, Long, String)]
    val creator = newCreator(station, spawned)
    creator.dispatchManaged(key, RailServiceConditions(10, Some(100), Some(2)), 20) shouldBe true
    val reduced = JsonUtil.fromJson[model.mobility.entity.state.SubwayState](spawned.head._3)
    reduced.startTick shouldBe 20L
    reduced.capacity shouldBe 100
    reduced.numberOfPorts shouldBe 2
    reduced.railOperatorId shouldBe Some(10L)
    reduced.railTechnicalSchedule.holds shouldBe List(technical)
    creator.dispatchManaged(key, RailServiceConditions(10), 30) shouldBe true
    JsonUtil.fromJson[model.mobility.entity.state.SubwayState](spawned.last._3).capacity shouldBe 200
  }

  it should "select inventory and explicit routes independently for each direction" in {
    import org.interscity.htc.model.rail.entity.state.model.*
    val out = RailServiceKey("line-1", "outbound")
    val in = RailServiceKey("line-1", "inbound")
    val station = stateWithRoute().copy(railBinding = Some(RailStationBinding(10,
      List(RailStationService(out, 10, true), RailStationService(in, 10, true)))),
      railRoutes = List(RailServiceRoute(out, List(RailRouteStop(1000, 2, 20))),
        RailServiceRoute(in, List(RailRouteStop(1001, 1, 10)))),
      subways = mutable.Map("line-1" -> mutable.Queue(subwayInfo(42).copy(direction = "inbound"), subwayInfo(41).copy(direction = "outbound"))))
    val spawned = mutable.ListBuffer.empty[(String, Long, String)]
    val creator = newCreator(station, spawned)
    creator.dispatchManaged(out, RailServiceConditions(10), 20) shouldBe true
    spawned.head._2 shouldBe 41L
    JsonUtil.fromJson[model.mobility.entity.state.SubwayState](spawned.head._3).destination shouldBe 20L
    creator.dispatchManaged(in, RailServiceConditions(10), 20) shouldBe true
    spawned.last._2 shouldBe 42L
    JsonUtil.fromJson[model.mobility.entity.state.SubwayState](spawned.last._3).destination shouldBe 10L
  }

}
