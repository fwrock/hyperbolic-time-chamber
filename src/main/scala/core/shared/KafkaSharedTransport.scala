package org.interscity.htc.core.shared

import com.typesafe.config.Config
import org.apache.kafka.clients.admin.{AdminClient, NewTopic}
import org.apache.kafka.clients.consumer.{Consumer, KafkaConsumer}
import org.apache.kafka.clients.producer.{Producer, KafkaProducer, ProducerRecord}
import org.apache.kafka.common.errors.{TopicExistsException, WakeupException}
import org.interscity.htc.core.util.json.JsonUtil
import java.time.Duration
import java.util.Properties
import java.util.concurrent.{ArrayBlockingQueue, ConcurrentHashMap, ExecutionException}
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.{Future, Promise}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

private[shared] final case class SharedSettings(bootstrapServers: String, topic: String,
  partitions: Int, replicationFactor: Short, retentionMs: Long, queueCapacity: Int, maxValueBytes: Int) {
  require(bootstrapServers.nonEmpty && topic.nonEmpty)
  require(partitions > 0 && replicationFactor > 0 && retentionMs > 0 && queueCapacity > 0 && maxValueBytes > 0)
}

private[shared] object SharedSettings {
  def from(config: Config): SharedSettings = {
    val c = config.getConfig("htc.shared-state")
    require(c.getInt("replication-factor") >= 1 && c.getInt("replication-factor") <= Short.MaxValue,
      "invalid shared topic replication factor")
    SharedSettings(c.getString("bootstrap-servers"), c.getString("topic"), c.getInt("partitions"),
      c.getInt("replication-factor").toShort, c.getDuration("retention").toMillis,
      c.getInt("queue-capacity"), Math.toIntExact(c.getBytes("max-value-bytes")))
  }
}

/** Kafka metadata calls, polling and producer admission all run outside actor dispatchers. */
private[shared] final class KafkaSharedTransport(settings: SharedSettings,
  clients: () => (Consumer[String, String], Producer[String, String]), ensureTopic: () => Unit)
  extends SharedTransport {
  private case class Pending(update: SharedUpdate, delivered: Promise[Unit])
  private val queue = new ArrayBlockingQueue[Pending](settings.queueCapacity)
  private val pending = ConcurrentHashMap.newKeySet[Promise[Unit]]()
  private val running = new AtomicBoolean(true)
  private val started = new AtomicBoolean()
  @volatile private var consumer: Consumer[String, String] = null
  @volatile private var worker: Thread = null

  override def offer(update: SharedUpdate): Option[Future[Unit]] = synchronized {
    val result = Promise[Unit]()
    if (!running.get()) None
    else {
      // Register before publishing the queue entry: an immediate broker callback can otherwise win this race.
      pending.add(result)
      if (queue.offer(Pending(update, result))) Some(result.future)
      else { pending.remove(result); None }
    }
  }

  override def start(receive: SharedUpdate => Unit, ready: () => Unit, failed: Throwable => Unit): Unit = {
    require(started.compareAndSet(false, true), "shared transport already started")
    worker = new Thread(() => run(receive, ready, failed), "htc-shared-state-kafka")
    worker.setDaemon(true)
    worker.start()
  }

  private def run(receive: SharedUpdate => Unit, ready: () => Unit, failed: Throwable => Unit): Unit = {
    var producer: Producer[String, String] = null
    def fail(error: Throwable): Unit = if (running.compareAndSet(true, false)) {
      pending.asScala.foreach(_.tryFailure(error))
      failed(error)
    }
    try {
      ensureTopic()
      if (running.get()) {
        val pair = clients()
        consumer = pair._1
        producer = pair._2
        val partitions = consumer.partitionsFor(settings.topic).asScala
          .map(p => new org.apache.kafka.common.TopicPartition(p.topic(), p.partition())).toList.asJava
        require(!partitions.isEmpty, "shared data topic has no partitions")
        require(partitions.size() == settings.partitions, "shared data partition count differs from configuration")
        // Every JVM consumes every partition; consumer groups must never divide this replica's input.
        consumer.assign(partitions)
        consumer.seekToBeginning(partitions)
        val initialEnd = consumer.endOffsets(partitions).asScala.toMap
        var announced = false
        while (running.get()) {
          consumer.poll(Duration.ofMillis(50)).asScala.foreach(r =>
            receive(JsonUtil.fromJson[SharedUpdate](r.value())))
          if (!announced && initialEnd.forall((partition, end) => consumer.position(partition) >= end)) {
            announced = true
            ready()
          }
          var batch = 0
          var next = queue.poll()
          while (next != null && batch < 256 && running.get()) {
            val sent = next
            producer.send(new ProducerRecord[String, String](settings.topic, sent.update.recordKey,
              JsonUtil.toJson(sent.update)), (_, error) => {
              if (error == null) sent.delivered.trySuccess(())
              else { sent.delivered.tryFailure(error); fail(error) }
              pending.remove(sent.delivered)
            })
            batch += 1
            next = if (batch < 256) queue.poll() else null
          }
        }
      }
    } catch {
      case _: WakeupException if !running.get() => ()
      case _: InterruptedException if !running.get() => ()
      case NonFatal(error) => fail(error)
    } finally {
      running.set(false)
      pending.asScala.foreach(_.tryFailure(new IllegalStateException("shared data transport ended")))
      pending.clear()
      queue.clear()
      if (consumer != null) try consumer.close(Duration.ZERO) catch { case NonFatal(_) => () }
      if (producer != null) try producer.close(Duration.ZERO) catch { case NonFatal(_) => () }
    }
  }

  override def close(): Unit = synchronized {
    running.set(false)
    pending.asScala.foreach(_.tryFailure(new IllegalStateException("shared data session ended before delivery")))
    pending.clear()
    queue.clear()
    if (consumer != null) consumer.wakeup()
    if (worker != null) worker.interrupt()
  }
}

private[shared] object KafkaSharedTransport {
  def apply(settings: SharedSettings): KafkaSharedTransport = new KafkaSharedTransport(settings,
    () => {
      val cp = new Properties()
      cp.setProperty("bootstrap.servers", settings.bootstrapServers)
      cp.setProperty("key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer")
      cp.setProperty("value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer")
      cp.setProperty("enable.auto.commit", "false")
      cp.setProperty("auto.offset.reset", "none")
      cp.setProperty("default.api.timeout.ms", "30000")
      val pp = new Properties()
      pp.setProperty("bootstrap.servers", settings.bootstrapServers)
      pp.setProperty("key.serializer", "org.apache.kafka.common.serialization.StringSerializer")
      pp.setProperty("value.serializer", "org.apache.kafka.common.serialization.StringSerializer")
      pp.setProperty("enable.idempotence", "true")
      pp.setProperty("acks", "all")
      pp.setProperty("max.block.ms", "1000")
      val maxRecordBytes = (settings.maxValueBytes.toLong * 6 + 65536).min(Int.MaxValue)
      pp.setProperty("buffer.memory", math.max(4194304L, maxRecordBytes * 2).toString)
      pp.setProperty("max.request.size", maxRecordBytes.toString)
      val producer = new KafkaProducer[String, String](pp)
      try (new KafkaConsumer[String, String](cp), producer)
      catch { case NonFatal(e) => producer.close(Duration.ZERO); throw e }
    },
    () => {
      val props = new Properties()
      props.setProperty("bootstrap.servers", settings.bootstrapServers)
      props.setProperty("default.api.timeout.ms", "30000")
      val admin = AdminClient.create(props)
      try {
        val topic = new NewTopic(settings.topic, settings.partitions, settings.replicationFactor)
        topic.configs(Map("cleanup.policy" -> "compact,delete", "retention.ms" -> settings.retentionMs.toString,
          "max.message.bytes" -> (settings.maxValueBytes.toLong * 6 + 65536).min(Int.MaxValue).toString).asJava)
        try admin.createTopics(List(topic).asJava).all().get()
        catch { case e: ExecutionException if e.getCause.isInstanceOf[TopicExistsException] => () }
      } finally admin.close(Duration.ZERO)
    })
}
