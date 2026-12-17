package org.interscity.htc.model.rail.support

import org.interscity.htc.core.shared.{SharedCodec, SharedKey, SharedSession}
import org.interscity.htc.core.entity.event.control.rollback.EventReadJournal
import org.interscity.htc.model.rail.entity.state.model.{RailProtestObservation, RailStationNotice, RailServiceNotice, RailVehicleNotice, RailServiceKey}
import org.interscity.htc.model.rail.entity.event.data.RailPublicationFailure
import scala.concurrent.ExecutionContext

object RailSharedData {
  private val protestCodec = SharedCodec.json[RailProtestObservation]("rail:link-protest:v1")
  private val stationCodec = SharedCodec.json[RailStationNotice]("rail:station-notice:v1")
  private val serviceCodec = SharedCodec.json[RailServiceNotice]("rail:dispatch-notice:v1")
  private val vehicleCodec = SharedCodec.json[RailVehicleNotice]("rail:vehicle-notice:v1")
  def serviceKey(stationId: Long, service: RailServiceKey): SharedKey[RailServiceNotice] =
    SharedKey("rail-service", s"dispatch/$stationId/${service.key}", serviceCodec)
  def vehicleKey(vehicleId: Long): SharedKey[RailVehicleNotice] = SharedKey("rail-service", s"vehicle/$vehicleId", vehicleCodec)
  def protestKey(linkId: Long): SharedKey[RailProtestObservation] = SharedKey("rail-environment", s"link/$linkId", protestCodec)
  def stationKey(stationId: Long): SharedKey[RailStationNotice] = SharedKey("rail-service", s"station/$stationId", stationCodec)
  def observation(session: SharedSession, linkId: Long, tick: Long): Option[RailProtestObservation] =
    EventReadJournal.read(s"rail:protest:$linkId") {
      session.get(protestKey(linkId)).map(_.value).filter(_.observedTick <= tick)
    }
  def publish[A](session: SharedSession, key: SharedKey[A], value: A, publisher: String,
    revision: Long, tick: Long, failed: RailPublicationFailure => Unit)(using ExecutionContext): Unit = {
    session.publish(key, value, publisher, revision, tick).failed.foreach(error => failed(RailPublicationFailure(key.name, error.toString)))
  }
}
