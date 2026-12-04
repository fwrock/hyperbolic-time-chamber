package org.interscity.htc
package model.mobility.util

/** Whether a scenario can ever route a pedestrian. `Person` and its civil specializations walk (PersonWalkingTripHandler and
  * the travel-time mode choice), so a scenario without one never needs the undirected pedestrian
  * graph and its landmark index.
  */
object PedestrianDemand {
  def mayWalk(classTypes: Iterable[String]): Boolean =
    classTypes.exists(classType => classType != null && (classType.split('.').last == "Person" ||
      org.interscity.htc.model.civil.CivilActorClasses.isMobileCivil(classType)))
}
