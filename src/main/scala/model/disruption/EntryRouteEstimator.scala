package org.interscity.htc.model.disruption

/** Unknown road conditions use a configurable speed prior, never the graph's distance weight as a time. */
final class EntryRouteEstimator(
  lengthFn: Long => Option[Double],
  routeFn: (Long, Long, Set[Long], Long => Double) => Option[List[RoadHop]]
) {
  def estimate(request: EntryRouteRequest): EntryRouteOptions = {
    val offer = request.offer
    val known = request.knownConditions.map(o => o.linkId -> o).toMap
    val closed = known.valuesIterator.filterNot(_.entryAllowed).map(_.linkId).toSet
    def cost(link: Long): Double = {
      if (closed.contains(link)) Double.PositiveInfinity
      else if (link == offer.observation.linkId) offer.estimatedTravelTicks.toDouble
      else lengthFn(link).filter(d => d.isFinite && d >= 0).fold(Double.PositiveInfinity) { distance =>
        val factor = known.get(link).map(_.movementFactor).getOrElse(1.0)
        if (factor <= 0) Double.PositiveInfinity
        else math.max(1.0, math.ceil(distance / request.assumedSpeedMps / request.secondsPerTick / factor))
      }
    }
    val validCurrent = request.remainingRoute.headOption.exists(h =>
      h.linkId == offer.observation.linkId && h.nodeId == offer.toNode) &&
      request.remainingRoute.lastOption.exists(_.nodeId == request.destinationNode)
    val tailCost = request.remainingRoute.drop(1).map(h => cost(h.linkId)).sum
    val current = Option.when(validCurrent && tailCost.isFinite && offer.observation.entryAllowed)(
      EntryRouteEstimate(request.remainingRoute, offer.estimatedTravelTicks.toDouble + tailCost))
    val nominal = current.map(_ => offer.nominalTravelTicks.toDouble + tailCost)
    val detour = routeFn(offer.fromNode, request.destinationNode, closed + offer.observation.linkId, cost)
      .flatMap { path =>
        val total = path.map(h => cost(h.linkId)).sum
        Option.when(total.isFinite)(EntryRouteEstimate(path, total))
      }
    EntryRouteOptions(current, detour, nominal)
  }
}
