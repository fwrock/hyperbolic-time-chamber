package org.interscity.htc.model.disruption

final case class MicroEntryEstimate(nominalTravelTicks: Long, estimatedTravelTicks: Long, movementFactor: Double)

/** A snapshot estimate: lane changes have a time cost, but future gaps and incident clearance are unknown. */
object MicroEntryEstimator {
  def estimate(view: MicroDisruptionView, from: Double, until: Double, entryLane: Int,
    usableLanes: Set[Int], exitLanes: Set[Int], canChangeLanes: Boolean,
    roadSpeed: Double, desiredSpeed: Double, initialSpeed: Double, acceleration: Double,
    queueEquivalent: Double, headwaySeconds: Double, laneChangeSeconds: Double,
    secondsPerTick: Double): Option[MicroEntryEstimate] = {
    require(from.isFinite && until.isFinite && from >= 0 && until >= from && until <= view.length,
      "invalid MICRO estimate section")
    require(List(roadSpeed,desiredSpeed,acceleration,secondsPerTick).forall(x => x.isFinite && x > 0) &&
      initialSpeed.isFinite && initialSpeed >= 0 && queueEquivalent.isFinite && queueEquivalent >= 0 &&
      headwaySeconds.isFinite && headwaySeconds >= 0 && laneChangeSeconds.isFinite && laneChangeSeconds >= 0,
      "invalid MICRO estimate parameters")
    def connected(a: Int, b: Int, lanes: Set[Int]): Boolean =
      canChangeLanes && (math.min(a,b) to math.max(a,b)).forall(lanes.contains) || a == b && lanes(a)
    def travel(events: List[RoadDisruption]): Option[(Double, Int)] = {
      val cuts = (List(from,until) ++ events.flatMap(e => List(e.fromPositionMeters,view.end(e)))
        .filter(p => from < p && p < until)).distinct.sorted
      var times = Map(entryLane -> 0.0)
      var previousOpen = Set.empty[Int]
      var bottleneck = usableLanes.size
      cuts.sliding(2).foreach {
        case List(a,b) =>
          val effects = events.filter(e => e.fromPositionMeters < b && view.end(e) > a)
          val open = usableLanes.filterNot(l => effects.exists(e => view.blocks(e,l)))
          bottleneck = math.min(bottleneck,open.size)
          times = open.toList.flatMap { lane =>
            val factor = effects.filter(e => view.slows(e,lane)).map(_.speedFactor).minOption.getOrElse(1.0)
            val speed = if (factor < 1.0) math.min(desiredSpeed, roadSpeed*factor) else desiredSpeed
            val traversal = (b-a)/speed
            val startup = if (a == from) {
              val v = math.min(initialSpeed,speed)
              val reach = (speed*speed-v*v)/(2*acceleration)
              val duration = if (b-a <= reach) (math.sqrt(v*v+2*acceleration*(b-a))-v)/acceleration
                else (speed-v)/acceleration + (b-a-reach)/speed
              duration-traversal
            } else 0.0
            times.iterator.filter { case (old,_) =>
              connected(old,lane,open) || connected(old,lane,previousOpen)
            }.map { case (old,time) => time+traversal+startup+math.abs(old-lane)*laneChangeSeconds }
              .minOption.map(lane -> _)
          }.toMap
          previousOpen = open
        case _ => ()
      }
      times.filter { case (l,_) => usableLanes(l) && exitLanes(l) }.values.minOption
        .map(t => (t,math.max(1,bottleneck)))
    }
    if (!usableLanes(entryLane) || !view.entryAllowed(from,until)) None
    else for {
      nominal <- travel(Nil)
      degraded <- travel(view.active)
    } yield {
      def ticks(seconds: Double): Long = math.max(1L,math.ceil(seconds/secondsPerTick-1e-9).toLong)
      val nominalSeconds = nominal._1 + queueEquivalent*headwaySeconds/nominal._2
      val degradedSeconds = degraded._1 + queueEquivalent*headwaySeconds/degraded._2
      MicroEntryEstimate(ticks(nominalSeconds),math.max(ticks(nominalSeconds),ticks(degradedSeconds)),
        if (degraded._1 > 0) math.min(1.0,nominal._1/degraded._1) else 1.0)
    }
  }
}
