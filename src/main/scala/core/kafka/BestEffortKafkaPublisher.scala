package org.interscity.htc
package core.kafka

import org.apache.kafka.clients.producer.{KafkaProducer, ProducerRecord}
import org.apache.kafka.common.serialization.{ByteArraySerializer, StringSerializer}
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}
import java.util.concurrent.locks.{LockSupport, ReentrantLock}
import scala.collection.mutable
import scala.util.control.NonFatal

/** Lossy wall-clock output: neither admission nor shutdown waits for the broker. */
final class BestEffortKafkaPublisher(
  capacity: Int, maxBytes: Long, maxAgeNanos: Long,
  transport: () => BestEffortKafkaPublisher.Transport,
  name: String = "live",
  clock: () => Long = () => System.nanoTime()
) extends AutoCloseable {
  import BestEffortKafkaPublisher.*
  require(capacity > 0 && maxBytes > 0 && maxAgeNanos > 0)
  private case class Pending(record: Record, admitted: Long)
  private val lock = new ReentrantLock()
  private val queue = mutable.Queue.empty[Pending]
  private var bytes = 0L
  private val running = new AtomicBoolean(true)
  val dropped = new AtomicLong()
  val sent = new AtomicLong()
  val failed = new AtomicLong()
  private val worker = new Thread(() => publish(), s"htc-best-effort-$name")
  worker.setDaemon(true)
  worker.start()

  /** A contended queue drops the update rather than delaying a simulation actor. */
  def offer(record: Record): Boolean = {
    if (!running.get() || record.payload.length > maxBytes || !lock.tryLock()) {
      dropped.incrementAndGet(); return false
    }
    try {
      if (!running.get()) { dropped.incrementAndGet(); return false }
      while (queue.nonEmpty && (queue.size >= capacity || bytes + record.payload.length > maxBytes)) {
        bytes -= queue.dequeue().record.payload.length
        dropped.incrementAndGet()
      }
      queue.enqueue(Pending(record, clock()))
      bytes += record.payload.length
    } finally lock.unlock()
    LockSupport.unpark(worker)
    true
  }

  def queued: (Int, Long) = {
    lock.lock()
    try (queue.size, bytes) finally lock.unlock()
  }

  private def poll(): Option[Pending] = {
    lock.lock()
    try {
      if (queue.isEmpty) None
      else { val next = queue.dequeue(); bytes -= next.record.payload.length; Some(next) }
    } finally lock.unlock()
  }

  private def publish(): Unit = {
    var client: Option[Transport] = None
    try while (running.get()) {
      poll() match {
        case None => LockSupport.parkNanos(10000000L)
        case Some(next) if clock() - next.admitted >= maxAgeNanos => dropped.incrementAndGet()
        case Some(next) =>
          try {
            if (client.isEmpty) client = Some(transport())
            // Producer initialization/metadata lookup may have consumed this frame's lifetime.
            if (clock() - next.admitted >= maxAgeNanos) dropped.incrementAndGet()
            else client.get.send(next.record, error => {
              if (error) failed.incrementAndGet() else sent.incrementAndGet()
            })
          } catch {
            case _: InterruptedException => ()
            case NonFatal(_) => failed.incrementAndGet()
          }
      }
    } finally client.foreach(c => try c.close() catch { case NonFatal(_) => () })
  }

  override def close(): Unit = {
    running.set(false)
    lock.lock()
    try { dropped.addAndGet(queue.size); queue.clear(); bytes = 0L } finally lock.unlock()
    worker.interrupt()
    LockSupport.unpark(worker)
  }
}

object BestEffortKafkaPublisher {
  final class RateGate(maxPerSecond: Int) {
    require(maxPerSecond > 0)
    private val interval = math.max(1L, 1000000000L / maxPerSecond)
    private val next = new AtomicLong(Long.MinValue)
    def admit(now: Long): Boolean = {
      val previous = next.get()
      now >= previous && next.compareAndSet(previous, now + interval)
    }
  }
  final case class Record(topic: String, key: String, payload: Array[Byte])
  trait Transport extends AutoCloseable {
    def send(record: Record, completed: Boolean => Unit): Unit
  }
  def kafka(bootstrapServers: String): Transport = {
    val props = new Properties()
    props.setProperty("bootstrap.servers", bootstrapServers)
    props.setProperty("key.serializer", classOf[StringSerializer].getName)
    props.setProperty("value.serializer", classOf[ByteArraySerializer].getName)
    props.setProperty("acks", "0")
    props.setProperty("enable.idempotence", "false")
    props.setProperty("retries", "0")
    props.setProperty("linger.ms", "5")
    props.setProperty("batch.size", "65536")
    props.setProperty("buffer.memory", "4194304")
    props.setProperty("max.block.ms", "25")
    props.setProperty("request.timeout.ms", "500")
    props.setProperty("delivery.timeout.ms", "1000")
    val producer = new KafkaProducer[String, Array[Byte]](props)
    new Transport {
      def send(record: Record, completed: Boolean => Unit): Unit = {
        producer.send(new ProducerRecord[String, Array[Byte]](record.topic, record.key, record.payload),
          (_, error) => completed(error != null))
        ()
      }
      def close(): Unit = producer.close(Duration.ZERO)
    }
  }
}
