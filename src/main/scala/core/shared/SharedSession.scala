package org.interscity.htc.core.shared

import java.util.concurrent.RejectedExecutionException
import scala.concurrent.Future
import scala.util.control.NonFatal

private[shared] trait SharedTransport extends AutoCloseable {
  def start(receive: SharedUpdate => Unit, ready: () => Unit, failed: Throwable => Unit): Unit
  def offer(update: SharedUpdate): Option[Future[Unit]]
}

/** A handle belongs to one run; retaining it cannot grant access to the next run. */
final class SharedSession private[shared](val runId: String, transport: SharedTransport, maxValueBytes: Int)
  extends AutoCloseable {
  private val replica = new SharedReplica(runId)
  @volatile private var active = true
  @volatile private var ready = false

  private[shared] def start(onReady: () => Unit, onFailure: Throwable => Unit): Unit =
    transport.start(
      update => synchronized { if (active) replica(update) },
      () => synchronized { if (active) { ready = true; onReady() } },
      error => { close(); onFailure(error) })

  private def requireReady(): Unit = require(active && ready, "shared data session is not ready or has ended")

  def get[A](key: SharedKey[A]): Option[SharedValue[A]] = {
    requireReady()
    replica.get(key)
  }

  def publish[A](key: SharedKey[A], value: A, publisherId: String, version: Long, simulationTick: Long): Future[Unit] =
    try {
      require(value != null, "use remove to delete a shared value")
      write(key, Some(key.codec.encode(value)), publisherId, version, simulationTick)
    } catch { case NonFatal(error) => Future.failed(error) }

  def remove[A](key: SharedKey[A], publisherId: String, version: Long, simulationTick: Long): Future[Unit] =
    write(key, None, publisherId, version, simulationTick)

  private def write[A](key: SharedKey[A], payload: Option[String], publisherId: String,
    version: Long, tick: Long): Future[Unit] = synchronized {
    try {
      requireReady()
      require(payload.forall(_.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= maxValueBytes),
        "shared value exceeds the configured limit")
      val update = SharedUpdate(runId, key.domain, key.name, key.codec.schemaId, publisherId, version, tick, payload)
      replica.check(update)
      require(replica.latest(key.domain, key.name).forall(_.version < version), "shared publication must advance the version")
      transport.offer(update) match {
        case Some(delivered) => replica(update); delivered
        case None => Future.failed(new RejectedExecutionException("shared data publication queue is full or closed"))
      }
    } catch { case NonFatal(error) => Future.failed(error) }
  }

  override def close(): Unit = synchronized {
    if (active) {
      active = false
      ready = false
      transport.close()
      replica.clear()
    }
  }
}
