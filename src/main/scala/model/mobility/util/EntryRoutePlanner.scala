package org.interscity.htc
package model.mobility.util

import org.interscity.htc.model.disruption.*

object EntryRoutePlanner {
  def estimate(request: EntryRouteRequest): EntryRouteOptions =
    new EntryRouteEstimator(
      id => CityMapUtil.edgeLabelsById.get(id).map(_.length),
      (from, to, excluded, cost) => CityMapUtil.compactGraph.shortestByCost(from, to, cost, excluded)
        .map(_.map { case (link, node) => RoadHop(link, node) })
    ).estimate(request)
}
