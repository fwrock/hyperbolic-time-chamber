package org.interscity.htc.model.mobility.support.subwaystation

import org.interscity.htc.model.mobility.entity.state.model.SubwayInformation

/** A dequeued-and-prepared subway (state built, route validated, `report()` already emitted)
  * whose irrevocable [[SubwayStationCreator.spawnPreparedSubway]] step has not yet run. See
  * `SubwayStationCreator.prepareSubwaysFrom`.
  */
case class PreparedSubway(subway: SubwayInformation, line: String, stateJson: String)
