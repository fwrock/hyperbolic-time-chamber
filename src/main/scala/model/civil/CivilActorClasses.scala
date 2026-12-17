package org.interscity.htc.model.civil

object CivilActorClasses {
  val CivilianAlias = "civil.actor.Civilian"
  val Environment = "civil.actor.CivilEnvironment"
  val DamageableItem = "civil.actor.DamageableItem"
  val PoliceTeam = "civil.actor.PoliceTeam"
  val ArrestTeam = "civil.actor.ArrestTeam"
  val PoliceAlias = "civil.actor.Police"
  def civilian(namespace: String): String = s"civil.coupling.mobility.$namespace.Civilian"
  def police(namespace: String): String = s"civil.coupling.mobility.$namespace.Police"

  private val civilianClasses = Set(CivilianAlias, civilian("hybrid"), civilian("mobility"))

  def isCivilian(classType: String): Boolean = classType != null &&
    civilianClasses.contains(classType.stripPrefix("org.interscity.htc.model."))
  def isPolice(classType: String): Boolean = classType != null &&
    Set(PoliceAlias, police("hybrid"), police("mobility")).contains(classType.stripPrefix("org.interscity.htc.model."))
  def isDamageableItem(classType: String): Boolean = classType != null && classType.stripPrefix("org.interscity.htc.model.") == DamageableItem
  def isMobileCivil(classType: String): Boolean = isCivilian(classType) || isPolice(classType)
}
