package org.interscity.htc.model.civil.support

import org.interscity.htc.model.civil.CivilActorClasses
import org.interscity.htc.model.civil.entity.state.*
import org.interscity.htc.model.civil.entity.event.*

object HarTeamRegistry {
  private def team(r: CivilEntityRef): Boolean = r.classType.stripPrefix("org.interscity.htc.model.") == CivilActorClasses.PoliceTeam
  def register(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawMembers: Vector[CivilEntityRef]): (CivilEnvironmentState, HarRegistryStatus) = {
    val source = HarTeamInterning.ref(rawSource)
    val members = rawMembers.map(HarTeamInterning.ref)
    if (!team(source) || members.isEmpty || members.size > 256 || !members.forall(m => CivilActorClasses.isPolice(m.classType)) ||
        members.map(_.key).distinct.size != members.size) return s -> HarRegistryStatus.Invalid
    val canonical = members.sortBy(_.key)
    s.harTeams.get(source.key) match {
      case Some(old) => s -> (if (old.members == canonical) HarRegistryStatus.Granted else HarRegistryStatus.Conflict)
      case None =>
        val occupied = s.harTeams.valuesIterator.flatMap(_.members.map(_.key)).toSet
        if (members.exists(m => occupied(m.key))) s -> HarRegistryStatus.Conflict
        else s.copy(harTeams = s.harTeams.updated(source.key, HarRegisteredTeam(source, canonical))) -> HarRegistryStatus.Granted
    }
  }
  def claim(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawClaim: HarCaptureClaim): (CivilEnvironmentState, HarRegistryStatus) = {
    val source = HarTeamInterning.ref(rawSource)
    val c = HarTeamInterning.claim(rawClaim)
    val roster = s.harTeams.get(source.key).map(_.members.map(_.key).toSet).getOrElse(Set.empty)
    if (s.harCapturedTargets.contains(c.target.target.key)) return s -> HarRegistryStatus.Invalid
    if (!team(source) || c.team.key != source.key || c.generation <= 0 || c.members.isEmpty || c.members.size > 256 ||
        c.worker.classType.stripPrefix("org.interscity.htc.model.") != CivilActorClasses.ArrestTeam ||
        c.target.mode != org.interscity.htc.model.civil.behavior.har.HarMode.Violent ||
        c.members.map(_.officer.key).distinct.size != c.members.size || !c.members.forall(m => roster(m.officer.key)))
      return s -> HarRegistryStatus.Invalid
    s.harClaimReceipts.get(source.key) match {
      case Some(previous) if c.generation <= previous.claim.generation =>
        val status = if (c != previous.claim) HarRegistryStatus.Invalid
          else if (previous.status == HarRegistryStatus.Granted && !s.harClaims.get(c.target.target.key).contains(c)) HarRegistryStatus.Invalid
          else previous.status
        return s -> status
      case _ => ()
    }
    def result(updated: CivilEnvironmentState, status: HarRegistryStatus) =
      updated.copy(harClaimReceipts = updated.harClaimReceipts.updated(source.key, HarClaimReceipt(c, status))) -> status
    s.harClaims.get(c.target.target.key) match {
      case Some(old) => result(s, if (old == c) HarRegistryStatus.Granted else HarRegistryStatus.Conflict)
      case None =>
        val used = s.harClaims.valuesIterator.flatMap(_.members.map(_.officer.key)).toSet
        if (s.harClaims.valuesIterator.exists(_.worker.key == c.worker.key) || c.members.exists(m => used(m.officer.key))) result(s, HarRegistryStatus.Busy)
        else result(s.copy(harClaims = s.harClaims.updated(c.target.target.key, c)), HarRegistryStatus.Granted)
    }
  }
  def release(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawClaim: HarCaptureClaim): CivilEnvironmentState = {
    val source = HarTeamInterning.ref(rawSource)
    val c = HarTeamInterning.claim(rawClaim)
    if ((source.key == c.team.key || source.key == c.worker.key) && s.harClaims.get(c.target.target.key).contains(c) &&
        !s.harCaptureAuthorizations.contains(c.target.target.key))
      s.copy(harClaims = s.harClaims - c.target.target.key) else s
  }
  def authorize(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawClaim: HarCaptureClaim): (CivilEnvironmentState, HarRegistryStatus) = {
    val source = HarTeamInterning.ref(rawSource); val c = HarTeamInterning.claim(rawClaim)
    if (source.key != c.target.target.key || !s.harClaims.get(source.key).contains(c) || s.harCapturedTargets.contains(source.key))
      s -> HarRegistryStatus.Invalid
    else s.copy(harCaptureAuthorizations = s.harCaptureAuthorizations.updated(source.key, c)) -> HarRegistryStatus.Granted
  }
  def commit(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawClaim: HarCaptureClaim): (CivilEnvironmentState, HarRegistryStatus) = {
    val source = HarTeamInterning.ref(rawSource); val c = HarTeamInterning.claim(rawClaim)
    if (source.key != c.target.target.key) s -> HarRegistryStatus.Invalid
    else if (s.harCapturedTargets.get(source.key).contains(c)) s -> HarRegistryStatus.Granted
    else if (!s.harCaptureAuthorizations.get(source.key).contains(c) || !s.harClaims.get(source.key).contains(c)) s -> HarRegistryStatus.Invalid
    else s.copy(harCaptureAuthorizations = s.harCaptureAuthorizations - source.key,
      harCapturedTargets = s.harCapturedTargets.updated(source.key, c)) -> HarRegistryStatus.Granted
  }
  def abort(s: CivilEnvironmentState, rawSource: CivilEntityRef, rawClaim: HarCaptureClaim): CivilEnvironmentState = {
    val source = HarTeamInterning.ref(rawSource); val c = HarTeamInterning.claim(rawClaim)
    if (source.key == c.target.target.key && s.harCaptureAuthorizations.get(source.key).contains(c))
      s.copy(harCaptureAuthorizations = s.harCaptureAuthorizations - source.key) else s
  }
}
