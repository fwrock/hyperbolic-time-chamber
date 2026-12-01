package org.interscity.htc
package core.actor.manager.report

import java.nio.file.Files
import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.concurrent.duration.*

class KafkaOutboxSpec extends AnyFlatSpec with Matchers {
  private def record(value: String) = KafkaOutbox.Record("test.topic", "entity", value.getBytes(UTF_8))

  "Kafka outbox" should "survive reopening and reclaim only the acknowledged prefix" in {
    val file = Files.createTempDirectory("htc-outbox").resolve("writer.sqlite")
    new KafkaOutbox(file).append(Vector(record("first"), record("second")))
    val reopened = new KafkaOutbox(file)
    reopened.size shouldBe (2L, 11L)
    val batch = reopened.pending(1, 1024)
    new String(batch.head.record.payload, UTF_8) shouldBe "first"
    reopened.acknowledge(batch.head.sequence)
    reopened.acknowledge(batch.head.sequence)
    reopened.size shouldBe (1L, 6L)
    new String(reopened.pending(10, 1024).head.record.payload, UTF_8) shouldBe "second"
  }

  it should "roll back an invalid append without publishing a successful prefix" in {
    val outbox = new KafkaOutbox(Files.createTempDirectory("htc-outbox").resolve("writer.sqlite"))
    outbox.append(Vector(record("saved")))
    intercept[IllegalArgumentException] {
      outbox.append(Vector(record("uncommitted"), KafkaOutbox.Record("test", "key", null)))
    }
    outbox.size shouldBe (1L, 5L)
    outbox.pending(10, 1024).size shouldBe 1
  }

  it should "bound relay reads by records and bytes while allowing one oversized record to progress" in {
    val outbox = new KafkaOutbox(Files.createTempDirectory("htc-outbox").resolve("writer.sqlite"))
    outbox.append(Vector.fill(10)(record("oversized")))
    outbox.pending(2, 1024).size shouldBe 2
    outbox.pending(10, 2).size shouldBe 1
    outbox.pending(10, 10).size shouldBe 1
  }

  "Kafka relay" should "retain failed publications for a subsequent process and preserve their wire bytes" in {
    val root = Files.createTempDirectory("htc-relay")
    val outbox = new KafkaOutbox(root.resolve("writer.sqlite"))
    outbox.append(Vector(record("first"), record("second")))
    val failed = KafkaOutboxRelay.drainOnce(root, 10, 1024) { (_, _) => throw new IllegalStateException("broker offline") }
    failed.published shouldBe 0L
    failed.pendingEvents shouldBe 2L
    failed.errors.mkString should include("broker offline")
    val delivered = scala.collection.mutable.ArrayBuffer.empty[String]
    val resumed = KafkaOutboxRelay.drainOnce(root, 10, 1024) { (_, entries) =>
      entries.foreach(e => delivered += new String(e.record.payload, UTF_8))
    }
    delivered.toVector shouldBe Vector("first", "second")
    resumed.published shouldBe 2L
    resumed.pendingEvents shouldBe 0L
    resumed.pendingBytes shouldBe 0L
  }

  it should "stop a batch on an already failed send instead of repeating the metadata timeout for every record" in {
    var attempts = 0
    val entries = Vector.tabulate(100)(i => KafkaOutbox.Stored(i.toLong, record("event")))
    intercept[java.util.concurrent.ExecutionException] {
      KafkaOutboxRelay.publishBatch(java.nio.file.Path.of("writer.sqlite"), entries) { _ =>
        attempts += 1
        java.util.concurrent.CompletableFuture.failedFuture[Unit](new IllegalStateException("metadata timeout"))
      }
    }
    attempts shouldBe 1
  }

  it should "leave concurrently appended records behind the acknowledged prefix" in {
    val root = Files.createTempDirectory("htc-relay")
    val file = root.resolve("writer.sqlite")
    new KafkaOutbox(file).append(Vector(record("first")))
    val result = KafkaOutboxRelay.drainOnce(root, 10, 1024) { (_, _) =>
      new KafkaOutbox(file).append(Vector(record("later")))
    }
    result.published shouldBe 1L
    result.pendingEvents shouldBe 1L
    new String(new KafkaOutbox(file).pending(10, 1024).head.record.payload, UTF_8) shouldBe "later"
  }

  it should "reclaim acknowledged records while the engine is continuously committing new ones" in {
    val root = Files.createTempDirectory("htc-relay-contention")
    val outbox = new KafkaOutbox(root.resolve("writer.sqlite"))
    outbox.append(Vector(record("seed")))
    val errors = new java.util.concurrent.ConcurrentLinkedQueue[Throwable]()
    val writer = new Thread(() => {
      try (1 to 200).foreach(i => outbox.append(Vector(record(i.toString))))
      catch { case e: Throwable => errors.add(e); () }
    })
    writer.start()
    var published = 0L
    val deadline = 15.seconds.fromNow
    while ((writer.isAlive || outbox.size._1 > 0) && deadline.hasTimeLeft()) {
      val result = KafkaOutboxRelay.drainOnce(root, 20, 1024)((_, _) => ())
      result.errors shouldBe empty
      published += result.published
    }
    writer.join(10000)
    writer.isAlive shouldBe false
    errors.isEmpty shouldBe true
    published shouldBe 201L
    outbox.size shouldBe (0L, 0L)
  }
}
