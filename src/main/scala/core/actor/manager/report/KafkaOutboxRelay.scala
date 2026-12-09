package org.interscity.htc
package core.actor.manager.report

import com.typesafe.config.ConfigFactory
import org.apache.kafka.clients.producer.{ KafkaProducer, ProducerRecord }
import org.apache.kafka.common.serialization.{ ByteArraySerializer, StringSerializer }
import org.interscity.htc.core.util.json.JsonUtil
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{ Files, Path, StandardCopyOption, StandardOpenOption }
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** Separate JVM: broker waits, retries and publisher memory cannot hold the engine's tick barrier. */
object KafkaOutboxRelay {
  final case class Summary(published: Long, pendingEvents: Long, pendingBytes: Long, errors: Vector[String])

  private[report] def publishBatch[A](file: Path, entries: Vector[KafkaOutbox.Stored])(
    send: ProducerRecord[String, Array[Byte]] => java.util.concurrent.Future[A]
  ): Unit = {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35)
    val sends = entries.map { entry =>
      if (System.nanoTime() >= deadline) throw new java.util.concurrent.TimeoutException("Kafka outbox batch publication timed out")
      val record = new ProducerRecord[String, Array[Byte]](entry.record.topic, entry.record.key, entry.record.payload)
      record.headers().add("htc-outbox-id", s"${file.getFileName}:${entry.sequence}".getBytes(UTF_8))
      val sent = send(record)
      // send may return an already failed future after a metadata timeout. Continuing
      // the whole batch would multiply max.block.ms by its number of records.
      if (sent.isDone) sent.get()
      sent
    }
    sends.foreach(_.get(math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
  }

  /** One bounded prefix per database gives concurrent runs a chance to publish on every pass. */
  def drainOnce(root: Path, limit: Int, maxBytes: Long)(publish: (Path, Vector[KafkaOutbox.Stored]) => Unit): Summary = {
    Files.createDirectories(root)
    val files = Using.resource(Files.list(root))(_.iterator().asScala.filter(_.getFileName.toString.endsWith(".sqlite")).toVector.sortBy(_.getFileName.toString))
    var published, pendingEvents, pendingBytes = 0L
    val errors = Vector.newBuilder[String]
    files.foreach { file =>
      val outbox = new KafkaOutbox(file)
      try {
        val entries = outbox.pending(limit, maxBytes)
        if (entries.nonEmpty) {
          publish(file, entries)
          outbox.acknowledge(entries.last.sequence)
          published += entries.size
        }
      } catch { case NonFatal(e) => errors += s"${file.getFileName}: ${e.getMessage}" }
      try {
        val (events, bytes) = outbox.size
        pendingEvents += events; pendingBytes += bytes
      } catch { case NonFatal(e) => errors += s"${file.getFileName} metadata: ${e.getMessage}" }
    }
    Summary(published, pendingEvents, pendingBytes, errors.result())
  }

  def main(args: Array[String]): Unit = {
    org.slf4j.LoggerFactory.getLogger("org.apache.kafka") match {
      case logger: ch.qos.logback.classic.Logger => logger.setLevel(ch.qos.logback.classic.Level.WARN)
      case _ => ()
    }
    val config = ConfigFactory.load()
    val root = Path.of(config.getString("htc.report-manager.kafka.outbox.directory")).toAbsolutePath
    Files.createDirectories(root)
    val limit = sys.env.getOrElse("HTC_KAFKA_OUTBOX_RELAY_BATCH_EVENTS", "1000").toInt
    val maxBytes = sys.env.getOrElse("HTC_KAFKA_OUTBOX_RELAY_BATCH_BYTES", "8388608").toLong
    require(limit > 0 && maxBytes > 0, "relay batch limits must be positive")
    val properties = new Properties()
    properties.setProperty("bootstrap.servers", config.getString("htc.report-manager.kafka.bootstrap-servers"))
    properties.setProperty("key.serializer", classOf[StringSerializer].getName)
    properties.setProperty("value.serializer", classOf[ByteArraySerializer].getName)
    properties.setProperty("acks", "all")
    properties.setProperty("enable.idempotence", "true")
    properties.setProperty("compression.type", "lz4")
    properties.setProperty("linger.ms", "5")
    properties.setProperty("batch.size", "65536")
    properties.setProperty("buffer.memory", "16777216")
    properties.setProperty("max.block.ms", "5000")
    properties.setProperty("request.timeout.ms", "10000")
    properties.setProperty("delivery.timeout.ms", "30000")
    val running = new AtomicBoolean(true)
    Runtime.getRuntime.addShutdownHook(new Thread(() => running.set(false), "outbox-relay-stop"))
    Using.resource(FileChannel.open(root.resolve(".relay.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) { channel =>
      val lock = channel.tryLock()
      require(lock != null, s"another publisher owns $root")
      try {
        val producer = new KafkaProducer[String, Array[Byte]](properties)
        var totalPublished = 0L
        var lastStatus = 0L
        var lastErrors = Vector.empty[String]
        println(s"[KAFKA-OUTBOX] relay started; directory=$root; engine-independent delivery")
        try while (running.get()) {
          val result = drainOnce(root, limit, maxBytes)((file, entries) => publishBatch(file, entries)(producer.send(_)))
          totalPublished += result.published
          if (result.errors != lastErrors) {
            println(s"[KAFKA-OUTBOX] pending=${result.pendingEvents} bytes=${result.pendingBytes} errors=${result.errors.mkString("; ")}")
            lastErrors = result.errors
          }
          val now = System.currentTimeMillis()
          if (now - lastStatus >= 1000) {
            val temporary = root.resolve("relay-status.json.tmp")
            Files.writeString(temporary, JsonUtil.toJson(Map("checkedAtMs" -> now, "publishedEvents" -> totalPublished,
              "pendingEvents" -> result.pendingEvents, "pendingPayloadBytes" -> result.pendingBytes,
              "errors" -> result.errors)))
            Files.move(temporary, root.resolve("relay-status.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            lastStatus = now
          }
          if (result.published == 0 || result.errors.nonEmpty) Thread.sleep(250)
        } finally producer.close(Duration.ofSeconds(5))
      } finally lock.release()
    }
  }
}
