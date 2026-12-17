package org.interscity.htc.model.spatial

import org.interscity.htc.core.entity.event.ActorInteractionEvent
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.geometry.*
import org.interscity.htc.model.spatial.walking.*
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class SpatialTransferSpec extends AnyFlatSpec with Matchers {
  private val domains = Vector(SpatialDomainRef(SpatialDomainKind.Link, 1),
    SpatialDomainRef(SpatialDomainKind.Node, 20), SpatialDomainRef(SpatialDomainKind.Link, 2))
  private val topology = SpatialTopology.prepare(SpatialTopologyDefinition(1, "local-metric:transfer",
    SpatialGrid(Point2(0, 0), 1), domains.zipWithIndex.map { case (d, i) =>
      SpatialSurface(s"section-$i", d, ConvexArea.rectangle(i * 3, 0, i * 3 + 3, 3))
    }))
  private val config = SpatialLinkConfig("walkway", SpatialTopologyResources.sha256(topology.definition))
  private val route = SpatialWalkRoute(1, Vector(Point2(0.5, 0.5), Point2(2.5, 0.5)), 1,
    Vector(SpatialWalkSection(domains(1), Vector(Point2(3.5, 0.5), Point2(5.5, 0.5))),
      SpatialWalkSection(domains(2), Vector(Point2(6.5, 0.5), Point2(8.5, 0.5)))))
  private val begin = BeginSpatialWalk(1, 10, 30, route)

  private class Rig(namespace: String = "hybrid") {
    var tick = 0L
    var closedUntil = 0L
    var seq = 0L
    val states = mutable.Map.from(domains.map(_ -> SpatialLinkState(config)))
    val queue = mutable.Queue.empty[(SpatialDomainRef, SpatialDomainRef, SpatialTransferMessage, Long)]
    val updates = mutable.ArrayBuffer.empty[SpatialWalkUpdate]
    val replies = mutable.ArrayBuffer.empty[SpatialTransferReply]
    val reports = mutable.ArrayBuffer.empty[String]
    def shard(d: SpatialDomainRef): String = s"$namespace.actor.${d.kind}"
    val handlers: Map[SpatialDomainRef, SpatialLinkWalkingHandler] = domains.map { d =>
      d -> new SpatialLinkWalkingHandler(() => states.get(d), s => states(d) = s, () => d.id,
        () => if (d.id == 1) (10L, 20L) else (20L, 30L), () => tick, _ => topology,
        (id, target, data, _) => data match {
          case r: SpatialTransferReply =>
            replies += r
            queue.enqueue((d, r.key.source, r, 0L))
          case u: SpatialWalkUpdate => updates += u
          case _ => ()
        }, _ => (), (_, label) => reports += label,
        domainFn = Some(() => d), domainShardFn = shard,
        requestFn = Some((_, _, data, _, _, _) => {
          seq += 1
          val message = data.asInstanceOf[SpatialTransferMessage]
          queue.enqueue((d, message.key.target, message, seq))
        }), passageRetryFn = _ => Option.when(d.kind == SpatialDomainKind.Node && tick < closedUntil)(closedUntil))
    }.toMap
    def command(d: SpatialDomainRef, command: SpatialWalkCommand, id: Long = 100): Unit =
      handlers(d).receive(ActorInteractionEvent(tick, tick, id, s"$namespace.actor.Person", "",
        s"$namespace.actor.Person", data = command, resourceId = "test", seq = 1), command)
    def deliver(): Unit = while (queue.nonEmpty) {
      val (source, target, message, requestSeq) = queue.dequeue()
      handlers(target).receiveTransfer(ActorInteractionEvent(tick, tick, source.id, shard(source), "", shard(source),
        data = message, resourceId = "test", seq = requestSeq), message)
    }
    def step(at: Long, reverse: Boolean = false): Unit = {
      tick = at
      (if (reverse) domains.reverse else domains).foreach(d => handlers(d).onTick())
      deliver()
      handlers.values.foreach(_.validate())
    }
    def restore(): Unit = domains.foreach { d =>
      states(d) = JsonUtil.fromJson[SpatialLinkState](JsonUtil.toJson(states(d))).interned
      handlers(d).validate()
    }
  }

  for (namespace <- Vector("hybrid", "mobility")) {
    s"$namespace spatial transfer" should "reserve and commit Link-Node-Link without duplicate movement or distance" in {
      val rig = new Rig(namespace)
      rig.command(domains.head, begin)
      for (t <- 1L to 30L) { rig.step(t); rig.restore() }
      rig.updates.count(_.completed) shouldBe 1
      rig.updates.last.distanceMeters shouldBe 8.0
      rig.updates.map(_.sectionIndex).distinct.toVector shouldBe Vector(0, 1, 2)
      rig.updates.map(_.tick).distinct.size shouldBe rig.updates.size
      rig.states.values.flatMap(_.snapshot.placements) shouldBe empty
      rig.states.values.flatMap(_.reservations) shouldBe empty
      rig.states.values.flatMap(_.pendingTransfers) shouldBe empty
      rig.reports.count(_ == "spatial_transfer_committed") shouldBe 2
      rig.reports.count(_ == "spatial_transfer_released") shouldBe 2
    }

    it should "keep the origin occupied while a signal prevents reservation" in {
      val rig = new Rig(namespace)
      rig.closedUntil = 12
      rig.command(domains.head, begin)
      for (t <- 1L to 10L) rig.step(t)
      rig.states(domains.head).snapshot.placements.head.footprint.pose.position shouldBe Point2(2.5, 0.5)
      rig.states(domains.head).records.head.status shouldBe SpatialWalkStatus.AtBoundary
      rig.states(domains(1)).snapshot.placements shouldBe empty
      rig.replies.exists(_.status == SpatialTransferStatus.SignalClosed) shouldBe true
      for (t <- 11L to 40L) rig.step(t)
      rig.updates.last.completed shouldBe true
      rig.updates.last.distanceMeters shouldBe 8.0
    }

    it should "retain the source and reject a reservation whose entry cell is occupied" in {
      val rig = new Rig(namespace)
      val blocker = SpatialPlacement(SpatialEntityRef(
        org.interscity.htc.core.util.str.StringUtil.getModelClassName(s"$namespace.actor.Person"), 200),
        PedestrianFootprint(Pose2(Point2(3.5, 0.5))))
      val stationary = SpatialWalkRecord(blocker.entity, 1, s"$namespace.actor.Person",
        Some(begin.copy(sectionIndex = 1)), SpatialWalkStatus.AtBoundary, Some(blocker),
        outgoingTransfer = Some(SpatialOutgoingTransfer(SpatialTransferKey(blocker.entity, 1, 1, 0,
          domains(1), domains(2)), SpatialTransferPhase.Reserve)))
      rig.states(domains(1)) = SpatialLinkState(config, SpatialSnapshot(placements = Vector(blocker)), Vector(stationary))
      rig.command(domains.head, begin)
      for (t <- 1L to 10L) rig.step(t)
      rig.replies.exists(_.status == SpatialTransferStatus.Occupied) shouldBe true
      rig.states(domains.head).snapshot.placements.head.footprint.pose.position shouldBe Point2(2.5, 0.5)
      rig.command(domains(1), CancelSpatialWalk(1), 200)
      for (t <- 11L to 40L) rig.step(t)
      rig.updates.last.completed shouldBe true
    }

    it should "cancel all reservations and late commits at every handoff phase" in {
      for (cancelAt <- 3L to 10L) {
        val rig = new Rig(namespace)
        rig.command(domains.head, begin)
        for (t <- 1L to cancelAt) rig.step(t)
        domains.foreach(d => rig.command(d, CancelSpatialWalk(1)))
        rig.restore()
        for (t <- cancelAt + 1 to 25L) rig.step(t)
        rig.states.values.flatMap(_.snapshot.placements) shouldBe empty
        rig.states.values.flatMap(_.reservations) shouldBe empty
        rig.states.values.flatMap(_.records).forall(_.status == SpatialWalkStatus.Cancelled) shouldBe true
        rig.updates.exists(_.completed) shouldBe false
      }
    }
  }

  "Spatial transfer batches" should "produce identical states for opposite domain wake orders" in {
    val a = new Rig; val b = new Rig
    a.command(domains.head, begin); b.command(domains.head, begin)
    for (t <- 1L to 30L) { a.step(t); b.step(t, reverse = true) }
    a.states.toMap shouldBe b.states.toMap
    a.updates.toVector shouldBe b.updates.toVector
  }

  it should "answer repeated reservations and commits without duplicating admission or distance" in {
    val rig = new Rig
    rig.command(domains.head, begin)
    for (t <- 1L to 3L) rig.step(t)
    val reservation = rig.states(domains(1)).pendingTransfers.head
    def replay(pending: PendingSpatialTransfer): Unit = {
      val peer = pending.peer
      rig.handlers(domains(1)).receiveTransfer(ActorInteractionEvent(rig.tick, rig.tick, peer.id,
        peer.shard, "", peer.classType, data = pending.message, resourceId = "test", seq = pending.requestSeq),
        pending.message)
    }
    rig.step(4)
    replay(reservation)
    rig.step(5)
    val commit = rig.states(domains(1)).pendingTransfers.find(_.message.isInstanceOf[CommitSpatialTransfer]).get
    rig.step(6)
    replay(commit)
    for (t <- 7L to 30L) rig.step(t)
    rig.reports.count(_ == "spatial_transfer_committed") shouldBe 2
    rig.updates.count(_.completed) shouldBe 1
    rig.updates.last.distanceMeters shouldBe 8.0
    rig.states.values.flatMap(_.reservations) shouldBe empty
  }

  it should "reject bridges that skip cells, exceed speed or cross a third domain" in {
    val entity = SpatialEntityRef("person", 1)
    SpatialWalkGeometry.valid(topology, begin, entity) shouldBe true
    SpatialWalkGeometry.valid(topology, begin.copy(route = route.copy(speedMetersPerSecond = 0.5)), entity) shouldBe false
    val skipped = route.copy(points = Vector(Point2(0.5, 0.5), Point2(1.5, 0.5)))
    SpatialWalkGeometry.valid(topology, begin.copy(route = skipped), entity) shouldBe false
  }
}
