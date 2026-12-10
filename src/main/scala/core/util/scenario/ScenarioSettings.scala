package org.interscity.htc
package core.util.scenario

import core.api.SimulatorSettingsRegistry
import core.entity.configuration.Simulation
import core.util.json.JsonUtil
import com.typesafe.config.*
import scala.jdk.CollectionConverters.*

/** Validates normalized settings without publishing a partial configuration. */
object ScenarioSettings {
  def read(simulation: Simulation): Config = {
    require(simulation.settings != null, "model settings cannot be null")
    require(simulation.executionSettings != null, "executionSettings cannot be null")
    simulation.settings.foreach { (key, value) =>
      require(SettingOwnership.keys.contains(key), s"Unknown parameter '$key'")
      require(Set(SettingOwnership.Scope.Model, SettingOwnership.Scope.Observation)(SettingOwnership.scope(key)),
        s"Parameter '$key' cannot be supplied by the model document")
      ScenarioContracts.validateParameter(key, value)
    }
    simulation.executionSettings.foreach { (key, value) =>
      SettingOwnership.requireScope(key, SettingOwnership.Scope.Execution, "execution settings")
      ScenarioContracts.validateParameter(key, value)
    }
    val values = simulation.settings ++ simulation.executionSettings
    val parsed = ConfigFactory.parseString(JsonUtil.toJson(values)).root()
    val supplied = values.keys.foldLeft(ConfigFactory.empty())((c,k) => c.withValue(k, parsed.get(k)))
    supplied.entrySet().asScala.foreach { entry =>
      val key = entry.getKey
      SimulatorSettingsRegistry.validate(key, SimulatorSettingsRegistry.renderValue(supplied, key))
        .foreach(error => throw new IllegalArgumentException(error))
    }
    supplied.withFallback(SettingOwnership.modelDefaults)
  }
}
