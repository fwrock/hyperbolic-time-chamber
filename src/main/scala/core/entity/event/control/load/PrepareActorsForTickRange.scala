package org.interscity.htc
package core.entity.event.control.load

import core.types.Tick

/** Prepare bounded source input without creating or enrolling simulation actors. */
case class PrepareActorsForTickRange(fromTick: Tick, toTick: Tick)
case class TickRangePrepared(sourceId: String, fromTick: Tick, toTick: Tick)
