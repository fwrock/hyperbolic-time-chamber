package org.interscity.htc.tools.rail

import java.nio.file.{Files, Path}
import org.interscity.htc.core.modelbinding.ModelBindings
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.rail.entity.configuration.RailScenarioConfiguration
import org.interscity.htc.model.rail.support.RailScenarioPreparation

object PrepareRailScenario {
  def main(args: Array[String]): Unit = {
    require(args.length == 3, "usage: PrepareRailScenario <input.json> <output-directory> <hybrid|mobility>")
    val namespace = args(2)
    require(ModelBindings.Known(namespace), "unknown mobility model namespace")
    val config = JsonUtil.fromJson[RailScenarioConfiguration](Files.readString(Path.of(args(0))))
    require(config.roadNetworkFile.isEmpty || config.roadLinks.isEmpty, "choose a road-network file or inline road links")
    val roads = config.roadNetworkFile.map { file =>
      val path = Path.of(args(0)).toAbsolutePath.getParent.resolve(file).normalize()
      RailRoadNetworkReader.read(namespace, path.toString)
    }.getOrElse(config.roadLinks)
    val plan = RailScenarioPreparation.prepare(config.lines, config.dispatchPoints, config.stationManagerOverrides,
      config.startTick, config.evaluationIntervalTicks, config.protestPolicies, roads, config.serviceChanges, config.technicalHolds, config.stationClosures)
    val actors = plan.operatorStates.toList.sortBy(_._1.toLong).map { case (id, state) =>
      Map("id" -> id.toLong, "typeActor" -> s"$namespace.actor.RailServiceManager",
        "data" -> Map("dataType" -> "model.rail.entity.state.RailServiceManagerState",
          "content" -> Map("startTick" -> state.startTick, "evaluationIntervalTicks" -> state.evaluationIntervalTicks,
            "lines" -> state.lines, "stations" -> state.stations, "protestPolicies" -> state.protestPolicies, "serviceChanges" -> state.serviceChanges,
            "technicalHolds" -> state.technicalHolds, "stationClosures" -> state.stationClosures)))
    }
    val output = Path.of(args(1))
    Files.createDirectories(output)
    Files.writeString(output.resolve("operators.json"), JsonUtil.toJson(actors) + "\n")
    Files.writeString(output.resolve("station-bindings.json"), JsonUtil.toJson(plan.stationBindings) + "\n")
  }
}
