package org.interscity.htc.tools.rail

import org.interscity.htc.model.rail.entity.configuration.RailRoadLink

object RailRoadNetworkReader {
  def read(namespace: String, path: String): List[RailRoadLink] = {
    val roads = namespace match {
      case "hybrid" =>
        org.interscity.htc.model.hybrid.util.CityMapUtil.prepareGlobalResource(path)
        org.interscity.htc.model.hybrid.util.CityMapUtil.cityMap.edges.toList.map(e =>
          RailRoadLink(e.label.id, e.source.id, e.target.id, e.label.length, e.label.sidewalk.enabled))
      case "mobility" =>
        org.interscity.htc.model.mobility.util.CityMapUtil.prepareGlobalResource(path)
        org.interscity.htc.model.mobility.util.CityMapUtil.cityMap.edges.toList.map(e =>
          RailRoadLink(e.label.id, e.source.id, e.target.id, e.label.length, e.label.sidewalk.enabled))
      case _ => throw new IllegalArgumentException("unknown rail road-network namespace")
    }
    roads.groupBy(_.id).toList.sortBy(_._1).map { case (_, copies) =>
      val first = copies.head
      require(copies.forall(r => Set(r.from, r.to) == Set(first.from, first.to) && r.lengthMeters == first.lengthMeters &&
        r.pedestrianAccess == first.pedestrianAccess), "road link ID refers to conflicting edges")
      first
    }
  }
}
