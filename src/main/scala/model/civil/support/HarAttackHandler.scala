package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.behavior.har.*
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*
import org.interscity.htc.model.spatial.*
import org.interscity.htc.model.spatial.geometry.Point2

final case class HarAttackCandidate(entity: CivilEntityRef, position: Point2, utility: Double)
object HarAttackPolicy {
  def candidates(seen: SpatialObservation, peers: Vector[HarCivilSignalReply]): Vector[HarAttackCandidate] = {
    val visible = seen.visible.map(p => HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType)).key).toSet
    val attacking = peers.filter(r => r.status == HarCivilSignalStatus.Complete && r.mode.contains(HarMode.Violent) && visible(r.civilian.key))
      .flatMap(_.social.flatMap(_.attackTarget)).groupMapReduce(_.key)(_ => 1)(_ + _)
    seen.visible.filter(p => CivilActorClasses.isPolice(p.entity.classType) || CivilActorClasses.isDamageableItem(p.entity.classType)).flatMap { p =>
      val entity = HarTeamInterning.ref(CivilEntityRef(p.entity.id, p.entity.classType))
      val d = seen.origin.distance(p.footprint.pose.position)
      Option.when(d > 0)(HarAttackCandidate(entity, p.footprint.pose.position,
        math.log(2.0 + attacking.getOrElse(entity.key, 0)) / math.log(2) / (d * d)))
    }.sortBy(c => (-c.utility, c.entity.key))
  }
}
trait HarAttackPort {
  def civil: CivilState
  def updateCivil(s: CivilState): Unit
  def tick: Long
  def origin: Option[Point2]
  def available: Boolean
  def request(p: HarAttackPending): Unit
  def report(data: Map[String, Any], label: String): Unit
}
final class HarAttackHandler(port: HarAttackPort) {
  def attempt(): Boolean = {
    val c = port.civil; val s = c.harAttack
    if (s.pending.nonEmpty) return true
    val config = c.config.harRuntime.flatMap(_.attack)
    if (config.isEmpty || c.harRuntime.phase != HarRuntimePhase.Running || c.harRuntime.lastWakeTick != port.tick ||
        c.harRuntime.pending.nonEmpty || c.harRuntime.mobilityWakeTick.exists(_ <= port.tick) || s.lastAttemptTick == port.tick || !port.available || port.origin.isEmpty ||
        c.harCapture.pending.nonEmpty || c.harCapture.captured.nonEmpty) return false
    val selected = Option.when(c.harState.exists(h => h.mode == HarMode.Violent && h.energy > 0))(
      c.harRuntime.attackCandidates.headOption).flatten
    port.updateCivil(c.copy(harAttack = s.copy(lastAttemptTick = port.tick, target = selected.map(_.entity))))
    selected match {
      case Some(target) if port.origin.get.distance(target.position) <= config.get.rangeMeters =>
        val sequence = Math.addExact(s.sequence, 1)
        val command = HarPhysicalAttack(sequence, port.tick - 1, target.position, config.get.rangeMeters, config.get.damagePerSecond)
        val pending = HarAttackPending(target.entity, command)
        port.updateCivil(port.civil.copy(harAttack = port.civil.harAttack.copy(sequence = sequence, pending = Some(pending))))
        port.request(pending)
        true
      case _ => false
    }
  }
  def replied(reply: HarPhysicalAttackReply): Unit = {
    val c = port.civil; val p = c.harAttack.pending.get
    val before = c.harState.get.energy
    val after = if (reply.result == HarAttackResult.Hit) before - c.harState.get.config.attackEnergyPerSecond else before
    require(after.isFinite, "HAR attack energy overflow")
    port.updateCivil(c.copy(harState = c.harState.map(_.copy(energy = after)), harAttack = c.harAttack.copy(pending = None)))
    port.report(Map("tick" -> port.tick, "as_of_tick" -> p.command.asOfTick, "attack_sequence" -> p.command.sequence,
      "target_id" -> p.target.id, "result" -> reply.result.toString, "energy_before" -> before, "energy" -> after), "har_attack_result")
  }
}
