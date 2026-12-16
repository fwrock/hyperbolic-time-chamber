package org.interscity.htc.model.spatial.walking

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.util.str.{StringPool, StringUtil}
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.*

final class SpatialLinkWalkingHandler(
  stateFn: () => Option[SpatialLinkState], setStateFn: SpatialLinkState => Unit,
  linkIdFn: () => Long, endpointsFn: () => (Long, Long), tickFn: () => Long,
  topologyFn: SpatialLinkConfig => SpatialTopology,
  sendFn: (Long, String, AnyRef, String) => Unit, scheduleFn: Long => Unit,
  reportFn: (Map[String, Any], String) => Unit,
  domainFn: Option[() => SpatialDomainRef] = None,
  domainShardFn: SpatialDomainRef => String = d => s"hybrid.actor.${d.kind}",
  requestFn: Option[(Long, String, AnyRef, String, String, String) => Unit] = None,
  consumeReplyFn: (String, String, Long) => Boolean = (_, _, _) => true,
  passageRetryFn: BeginSpatialWalk => Option[Long] = _ => None
) {
  private def domain: SpatialDomainRef = domainFn.map(_()).getOrElse(SpatialDomainRef(SpatialDomainKind.Link, linkIdFn()))
  private def kernel(s: SpatialLinkState) = new SpatialOccupancy(topologyFn(s.config),
    Some(domain))
  private def order(entity: SpatialEntityRef) = (entity.classType, entity.id)
  private def answer(p: PendingSpatialWalk, status: SpatialWalkStatus,
    record: Option[SpatialWalkRecord] = None, retry: Option[Long] = None): Unit = p.command match {
    case move: MoveSpatialHold => answerMove(p, SpatialHoldMoveResult(move, status, record.flatMap(_.placement), 0, tickFn()))
    case _ => sendFn(p.entity.id, p.replyShard, SpatialWalkReply(p.command.generation, p.requestSeq, status,
        record.flatMap(_.placement), record.map(_.distanceMeters).getOrElse(0.0), tickFn(), retry),
        SpatialWalkEventType.SpatialWalkReply.toString)
  }
  private def answerMove(p: PendingSpatialWalk, result: SpatialHoldMoveResult): Unit =
    sendFn(p.entity.id, p.replyShard, SpatialHoldMoveReply(result.command.generation, result.command.motionId,
      p.requestSeq, result.status, result.placement, result.distanceMeters, result.tick), SpatialWalkEventType.SpatialHoldMoveReply.toString)

  private lazy val transfers = new SpatialTransferHandler(() => domain, tickFn, kernel, validRoute,
    passageRetryFn, (target, message) => {
      val kind = SpatialWalkEventType.SpatialTransferRequest.toString
      requestFn match {
        case Some(request) => request(target.id, domainShardFn(target), message, kind,
          SpatialTransferProtocol.replyKey(message.key, message.phase), SpatialTransferProtocol.replyKind(message.phase))
        case None => sendFn(target.id, domainShardFn(target), message, kind)
      }
    }, sendFn, reportFn)

  def observeSignal(originId: Long, allowed: Boolean, nextTick: Long, previousAllowed: Boolean, previousNextTick: Long): Unit =
    stateFn().foreach { s =>
      val old = s.signalHistory.find(_.originId == originId)
      val sameTick = old.filter(_.effectiveTick == tickFn())
      require(old.forall(_.effectiveTick <= tickFn()), "spatial signal update went into the past")
      val observation = SpatialSignalObservation(originId, tickFn(), allowed, nextTick,
        sameTick.map(_.previousAllowed).getOrElse(previousAllowed), sameTick.map(_.previousNextTick).getOrElse(previousNextTick))
      setStateFn(s.copy(signalHistory = s.signalHistory.filterNot(_.originId == originId) :+ observation))
    }

  def receiveTransfer(event: ActorInteractionEvent, message: SpatialTransferMessage): Unit = {
    val peer = SpatialTransferPeer(event.actorRefId, StringPool.intern(StringUtil.getModelClassName(event.actorClassType)),
      StringPool.intern(event.shardRefId))
    val pending = PendingSpatialTransfer(peer, event.seq, tickFn(), message)
    val reply = message.isInstanceOf[SpatialTransferReply]
    val expected = if (reply) message.key.target else message.key.source
    val validPeer = peer.id == expected.id && peer.classType == StringUtil.getModelClassName(domainShardFn(expected))
    val validTarget = (if (reply) message.key.source else message.key.target) == domain
    if (!validPeer || !validTarget) {
      if (!reply) transfers.reject(pending, SpatialTransferStatus.InvalidRoute)
      return
    }
    if (reply) {
      val response = message.asInstanceOf[SpatialTransferReply]
      if (!consumeReplyFn(SpatialTransferProtocol.replyKey(message.key, message.phase),
        SpatialTransferProtocol.replyKind(message.phase), response.requestSeq)) return
    }
    stateFn() match {
      case None => if (!reply) transfers.reject(pending, SpatialTransferStatus.Disabled)
      case Some(s) if s.pendingTransfers.contains(pending) => ()
      case Some(s) if !reply && s.pendingTransfers.size + s.pending.size >= s.config.maxPendingCommands =>
        transfers.reject(pending, SpatialTransferStatus.BudgetExceeded)
      case Some(s) =>
        // Replies complete existing bounded obligations and must not be dropped behind new requests.
        setStateFn(s.copy(pendingTransfers = s.pendingTransfers :+ pending))
        scheduleFn(Math.addExact(tickFn(), 1L))
    }
  }

  def validate(): Unit = stateFn().foreach { s =>
    val solver = kernel(s)
    require(solver.occupiedCells(SpatialDomainOccupancy.effective(s)).isRight, "invalid restored spatial occupancy")
    require(s.records.map(_.entity).distinct.size == s.records.size, "duplicate physical walk identity")
    require((s.records.map(_.entity) ++ s.reservations.map(_.offer.key.entity)).distinct.size <= s.config.maxEntities &&
      s.pending.size + s.pendingTransfers.count(p => !p.message.isInstanceOf[SpatialTransferReply]) <= s.config.maxPendingCommands,
      "restored physical walking exceeds its configured budgets")
    val active = s.records.filter(SpatialDomainOccupancy.ownsPosition)
    require(active.forall(r => r.begin.nonEmpty && r.placement.nonEmpty), "active walk has no route or location")
    require(active.flatMap(_.placement).sortBy(p => order(p.entity)) == s.snapshot.placements.sortBy(p => order(p.entity)),
      "physical walk records differ from authoritative occupancy")
  }

  def receive(event: ActorInteractionEvent, command: SpatialWalkCommand): Unit = {
    val entity = SpatialEntityRef(StringPool.intern(StringUtil.getModelClassName(event.actorClassType)), event.actorRefId)
    val pending = PendingSpatialWalk(entity, StringPool.intern(event.shardRefId), event.seq, tickFn(), command)
    stateFn() match {
      case None => answer(pending, SpatialWalkStatus.Disabled)
      case Some(s) if s.pending.contains(pending) => ()
      case Some(s) if s.pending.size + s.pendingTransfers.size >= s.config.maxPendingCommands =>
        answer(pending, SpatialWalkStatus.BudgetExceeded)
      case Some(s) =>
        setStateFn(s.copy(pending = s.pending :+ pending))
        scheduleFn(Math.addExact(tickFn(), 1L))
    }
  }

  private def validRoute(s: SpatialLinkState, begin: BeginSpatialWalk, entity: SpatialEntityRef): Boolean = {
    val sections = begin.route.sections
    val index = begin.sectionIndex
    if (sections(index).domain != domain) return false
    if (domain.kind == SpatialDomainKind.Link) {
      val start = if (index == 0) begin.originNodeId else sections(index - 1).domain.id
      val end = if (index == sections.size - 1) begin.destinationNodeId else sections(index + 1).domain.id
      val ends = endpointsFn()
      if (!((start, end) == ends || (end, start) == ends)) return false
    }
    SpatialWalkGeometry.valid(topologyFn(s.config), begin, entity)
  }

  def onTick(): Option[Long] = stateFn().flatMap { original =>
    val tick = tickFn()
    require(tick >= original.snapshot.tick, "cannot integrate physical walking into the past")
    val solver = kernel(original)
    var s = SpatialPerception.checkpoint(original, tick)
    val due = s.pending.filter(_.receivedTick < tick).sortBy(p =>
      (p.receivedTick, p.entity.classType, p.entity.id, p.command.generation,
        if (p.command.isInstanceOf[CancelSpatialWalk]) 0 else 1,
        p.command match { case m: MoveSpatialHold => m.motionId; case _ => 0L }, p.requestSeq))
    val motion = SpatialHoldMotion.prepare(s, due, tick, topologyFn(s.config), domain)
    motion.replies.foreach { case (pending, result) => answerMove(pending, result) }
    var swept = if (tick == original.snapshot.tick) original.sweptPedestrianCells.toSet else Set.empty[SpatialCellId]
    val active = s.records.filter(r => r.status == SpatialWalkStatus.Started && r.admittedTick < tick)
    if ((active.nonEmpty || motion.moves.nonEmpty) && tick > s.snapshot.tick) {
      require(active.isEmpty || tick == Math.addExact(s.snapshot.tick, 1L), "physical walking skipped an integration interval")
      val intents = active.map { r =>
        val route = r.begin.get.route
        val pose = r.placement.get.footprint.pose
        val target = route.sections(r.begin.get.sectionIndex).points(r.nextPoint)
        val distance = math.hypot(target.x - pose.position.x, target.y - pose.position.y)
        val destination = if (distance <= route.speedMetersPerSecond) target
          else pose.position.interpolate(target, route.speedMetersPerSecond / distance)
        SpatialMotionIntent(r.entity, r.placement.get.revision,
          Pose2(destination, pose.headingRadians))
      }
      val resolved = solver.resolve(SpatialDomainOccupancy.effective(s), intents ++ motion.intents, tick)
      val positions = resolved.snapshot.placements.map(p => p.entity -> p).toMap
      var snapshot = SpatialDomainOccupancy.actual(s, resolved.snapshot, s.snapshot.placements.map(_.entity).toSet)
      val activeEntities = active.map(_.entity).toSet
      val heldMoves = motion.moves.map(p => p.entity -> p).toMap
      val acceptedEntities = resolved.accepted.toSet
      val rejections = resolved.rejected.map(r => r.entity -> r.reason).toMap
      val records = s.records.map { record =>
        val heldMove = heldMoves.get(record.entity)
        if (heldMove.nonEmpty) {
          val pending = heldMove.get
          val placement = positions(record.entity)
          val accepted = acceptedEntities(record.entity)
          val rejection = rejections.get(record.entity)
          val status = if (accepted) SpatialWalkStatus.Holding
            else if (rejection.exists(r => r == SpatialRejection.Occupied || r == SpatialRejection.TrajectoryConflict)) SpatialWalkStatus.Occupied
            else SpatialWalkStatus.InvalidRoute
          val distance = record.placement.get.footprint.pose.position.distance(placement.footprint.pose.position)
          if (accepted && (s.config.road.nonEmpty || s.config.junction.nonEmpty))
            swept ++= solver.sweptCells(record.placement.get.footprint, placement.footprint.pose).toOption.get
          val result = SpatialHoldMoveResult(pending.command.asInstanceOf[MoveSpatialHold], status, Some(placement), distance, tick)
          answerMove(pending, result)
          reportFn(Map("domain_kind" -> domain.kind.toString, "domain_id" -> domain.id.toString,
            "person_id" -> record.entity.id.toString, "tick" -> tick, "motion_id" -> result.command.motionId,
            "x_m" -> placement.footprint.pose.position.x, "y_m" -> placement.footprint.pose.position.y,
            "distance_m" -> distance, "status" -> status.toString), "spatial_hold_moved")
          record.copy(placement = Some(placement), lastHoldMove = Some(result))
        } else if (!activeEntities(record.entity)) record
        else {
          val placement = positions(record.entity)
          val from = record.placement.get.footprint.pose.position
          val to = placement.footprint.pose.position
          if (s.config.road.nonEmpty || s.config.junction.nonEmpty)
            swept ++= solver.sweptCells(record.placement.get.footprint, placement.footprint.pose).toOption.get
          val distance = record.distanceMeters + math.hypot(to.x - from.x, to.y - from.y)
          val begin = record.begin.get
          val points = begin.route.sections(begin.sectionIndex).points
          val atPoint = to == points(record.nextPoint)
          val boundary = atPoint && record.nextPoint == points.size - 1
          val done = boundary && begin.sectionIndex == begin.route.sections.size - 1
          if (done && !begin.route.holdAtDestination) snapshot = solver.remove(snapshot, record.entity)
          val updated = record.copy(placement = Some(placement), distanceMeters = distance,
            nextPoint = if (atPoint && !boundary) record.nextPoint + 1 else record.nextPoint,
            status = if (done && begin.route.holdAtDestination) SpatialWalkStatus.Holding
              else if (done) SpatialWalkStatus.Completed else if (boundary) SpatialWalkStatus.AtBoundary else SpatialWalkStatus.Started)
          sendFn(record.entity.id, record.replyShard, SpatialWalkUpdate(record.generation, placement,
            distance, done, tick, begin.sectionIndex), SpatialWalkEventType.SpatialWalkUpdate.toString)
          reportFn(Map("domain_kind" -> domain.kind.toString, "domain_id" -> domain.id.toString,
            "section_index" -> begin.sectionIndex, "person_id" -> record.entity.id.toString,
            "class_type" -> record.entity.classType, "tick" -> tick, "x_m" -> to.x, "y_m" -> to.y,
            "distance_m" -> distance, "completed" -> done), "spatial_walk_progress")
          updated
        }
      }
      s = s.copy(snapshot = snapshot, records = records)
    }

    s = s.copy(pending = s.pending.filter(_.receivedTick >= tick),
      snapshot = SpatialDomainOccupancy.actual(s, solver.resolve(SpatialDomainOccupancy.effective(s), Vector.empty, tick).snapshot,
        s.snapshot.placements.map(_.entity).toSet))
    due.filterNot(_.command.isInstanceOf[MoveSpatialHold]).foreach { p =>
      val previous = s.records.find(_.entity == p.entity)
      def record(value: SpatialWalkRecord): Unit =
        s = s.copy(records = (s.records.filterNot(_.entity == p.entity) :+ value).sortBy(r => order(r.entity)))
      if (previous.exists(_.generation > p.command.generation)) answer(p, SpatialWalkStatus.StaleGeneration)
      else if (previous.isEmpty && !s.reservations.exists(_.offer.key.entity == p.entity) && (s.records.map(_.entity) ++ s.reservations.map(_.offer.key.entity)).distinct.size >= s.config.maxEntities)
        answer(p, SpatialWalkStatus.BudgetExceeded)
      else p.command match {
        case _: MoveSpatialHold => () // Already resolved in the common movement batch.
        case _: CancelSpatialWalk =>
          if (previous.exists(r => r.generation == p.command.generation && r.status == SpatialWalkStatus.Completed))
            answer(p, SpatialWalkStatus.Completed, previous)
          else if (previous.exists(r => r.generation < p.command.generation &&
            (SpatialDomainOccupancy.ownsPosition(r) || r.status == SpatialWalkStatus.Transferring)))
            answer(p, SpatialWalkStatus.StaleGeneration)
          else {
            s = s.copy(snapshot = solver.remove(s.snapshot, p.entity), reservations = s.reservations.filterNot(r =>
              r.offer.key.entity == p.entity && r.offer.key.generation <= p.command.generation))
            val cancelled = previous.filter(_.generation == p.command.generation)
              .getOrElse(SpatialWalkRecord(p.entity, p.command.generation, p.replyShard, None,
                SpatialWalkStatus.Cancelled, None)).copy(status = SpatialWalkStatus.Cancelled,
                  outgoingTransfer = None, transferRetryAt = None)
            record(cancelled)
            answer(p, SpatialWalkStatus.Cancelled, Some(cancelled))
          }
        case begin: BeginSpatialWalk =>
          previous match {
            case Some(old) if old.generation == begin.generation =>
              if (old.begin.exists(_ != begin)) answer(p, SpatialWalkStatus.InvalidRoute)
              else answer(p, old.status, Some(old))
            case Some(old) if old.status == SpatialWalkStatus.Holding && begin.sectionIndex == 0 &&
                old.placement.exists(_.footprint.pose.position == begin.route.points.head) && validRoute(s, begin, p.entity) =>
              val started = SpatialWalkRecord(p.entity, begin.generation, p.replyShard, Some(begin),
                SpatialWalkStatus.Started, old.placement, admittedTick = tick,
                nextPoint = if (begin.route.points.size == 1) 0 else 1)
              record(started)
              answer(p, SpatialWalkStatus.Started, Some(started))
            case Some(old) if SpatialDomainOccupancy.ownsPosition(old) || old.status == SpatialWalkStatus.Transferring =>
              answer(p, SpatialWalkStatus.StaleGeneration)
            case _ if begin.sectionIndex != 0 || !validRoute(s, begin, p.entity) => answer(p, SpatialWalkStatus.InvalidRoute)
            case _ =>
              val placement = SpatialPlacement(p.entity, PedestrianFootprint(Pose2(begin.route.points.head)))
              solver.add(SpatialDomainOccupancy.effective(s), placement) match {
                case Left(_) => answer(p, SpatialWalkStatus.Occupied, retry = Some(Math.addExact(tick, 1L)))
                case Right(snapshot) =>
                  val started = SpatialWalkRecord(p.entity, begin.generation, p.replyShard, Some(begin),
                    SpatialWalkStatus.Started, Some(placement), admittedTick = tick,
                    nextPoint = if (begin.route.points.size == 1) 0 else 1)
                  s = s.copy(snapshot = SpatialDomainOccupancy.actual(s, snapshot, s.snapshot.placements.map(_.entity).toSet + p.entity))
                  record(started)
                  answer(p, SpatialWalkStatus.Started, Some(started))
              }
          }
      }
    }
    val dueTransfers = s.pendingTransfers.filter(_.receivedTick < tick).sortBy(p =>
      (p.receivedTick, p.message.key.entity.classType, p.message.key.entity.id, p.message.key.generation,
        p.message.key.sourceSection, p.message.phase.ordinal, p.requestSeq))
    s = s.copy(pendingTransfers = s.pendingTransfers.filter(_.receivedTick >= tick))
    dueTransfers.foreach(p => s = transfers.process(s, p))
    s = transfers.startReady(s)
    s = s.copy(sweptPedestrianCells = swept.toVector.sortBy(c => (c.column, c.row)))
    setStateFn(s)
    val pendingTick = (s.pending.map(_.receivedTick) ++ s.pendingTransfers.map(_.receivedTick))
      .map(t => Math.addExact(t, 1L)).minOption
    val activeTick = Option.when(s.records.exists(_.status == SpatialWalkStatus.Started))(Math.addExact(tick, 1L))
    val retryTick = s.records.filter(r => r.status == SpatialWalkStatus.AtBoundary && r.outgoingTransfer.isEmpty)
      .flatMap(_.transferRetryAt).minOption
    (pendingTick ++ activeTick ++ retryTick).minOption
  }
}
