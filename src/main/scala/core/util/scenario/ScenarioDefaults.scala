package org.interscity.htc
package core.util.scenario

import com.typesafe.config.{Config, ConfigFactory, ConfigParseOptions}

/** Model defaults are independent of deployment profiles and environment substitutions. */
object ScenarioDefaults {
  lazy val config: Config = ConfigFactory.parseResources(
    "config/scenario-defaults.json", ConfigParseOptions.defaults().setAllowMissing(false))
}
