package org.interscity.htc.model.civil.support

import org.interscity.htc.core.change.EntityChangeHandler
import org.interscity.htc.model.civil.{CivilActorClasses}
import org.interscity.htc.model.civil.entity.state.CivilEnvironmentState
import org.interscity.htc.model.configuration.BuiltinModelModules

final class CivilEnvironmentChanges(val modelId: String) extends EntityChangeHandler[CivilEnvironmentState] {
  val classType = CivilActorClasses.Environment
  val schema = BuiltinModelModules.environmentSchema
  def parameters(state: CivilEnvironmentState): String = s"""{"legitimacy":${state.legitimacy}}"""
  def applyParameters(state: CivilEnvironmentState, json: String): CivilEnvironmentState =
    state.copy(legitimacy = CivilEnvironmentChanges.mapper.readTree(json).path("legitimacy").asDouble())
}

private object CivilEnvironmentChanges {
  val mapper = new com.fasterxml.jackson.databind.ObjectMapper()
}
