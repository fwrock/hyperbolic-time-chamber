package org.interscity.htc.core.shared

import scala.concurrent.Future
import scala.collection.mutable

final class RailTestTransport extends SharedTransport {
  private var receiver: SharedUpdate => Unit = _ => ()
  val pending: mutable.ArrayBuffer[SharedUpdate] = mutable.ArrayBuffer.empty
  def start(receive: SharedUpdate => Unit, ready: () => Unit, failed: Throwable => Unit): Unit = {
    receiver = receive
    ready()
  }
  def offer(update: SharedUpdate): Option[Future[Unit]] = {
    pending += update
    Some(Future.successful(()))
  }
  def deliverTo(other: RailTestTransport): Unit = {
    pending.foreach(other.receiver)
    pending.clear()
  }
  def close(): Unit = ()
}
