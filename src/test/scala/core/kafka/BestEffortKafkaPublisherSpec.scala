package org.interscity.htc
package core.kafka

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.util.concurrent.{CountDownLatch, LinkedBlockingQueue, TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.duration.*

class BestEffortKafkaPublisherSpec extends AnyFlatSpec with Matchers {
  import BestEffortKafkaPublisher.*
  private def record(id: Int) = Record("live", id.toString, Array.fill[Byte](4)(1))
  "wall-clock admission" should "skip excess frames before snapshot serialization" in {
    val gate = new RateGate(10000)
    gate.admit(0) shouldBe true
    gate.admit(0) shouldBe false
    gate.admit(99999) shouldBe false
    gate.admit(100000) shouldBe true
    gate.admit(100000) shouldBe false
  }
  private def eventuallyTrue(test: => Boolean): Unit = {
    val deadline = 3.seconds.fromNow
    while (!test && deadline.hasTimeLeft()) Thread.sleep(5)
    test shouldBe true
  }

  "best-effort output" should "keep recent frames within both bounds without waiting for a blocked broker" in {
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val delivered = new LinkedBlockingQueue[String]()
    val publisher = new BestEffortKafkaPublisher(2, 8, 1000000000L, () => new Transport {
      def send(r: Record, done: Boolean => Unit): Unit = {
        if (r.key == "0") { entered.countDown(); release.await() }
        delivered.add(r.key); done(false)
      }
      def close(): Unit = ()
    }, clock = () => 0L)
    try {
      publisher.offer(record(0)) shouldBe true
      entered.await(3, TimeUnit.SECONDS) shouldBe true
      val started = System.nanoTime()
      (1 to 10000).foreach(i => publisher.offer(record(i)))
      (System.nanoTime() - started).nanos should be < 1.second
      publisher.queued shouldBe (2, 8L)
      publisher.dropped.get() shouldBe 9998L
      release.countDown()
      delivered.poll(3, TimeUnit.SECONDS) shouldBe "0"
      delivered.poll(3, TimeUnit.SECONDS) shouldBe "9999"
      delivered.poll(3, TimeUnit.SECONDS) shouldBe "10000"
    } finally { release.countDown(); publisher.close() }
  }

  it should "discard stale updates instead of replaying them after a slow transport recovers" in {
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val now = new AtomicLong()
    val delivered = new LinkedBlockingQueue[String]()
    val publisher = new BestEffortKafkaPublisher(4, 16, 100, () => new Transport {
      def send(r: Record, done: Boolean => Unit): Unit = {
        if (r.key == "0") { entered.countDown(); release.await() }
        delivered.add(r.key); done(false)
      }
      def close(): Unit = ()
    }, clock = () => now.get())
    try {
      publisher.offer(record(0)); entered.await(3, TimeUnit.SECONDS) shouldBe true
      publisher.offer(record(1)); now.set(1000); publisher.offer(record(2))
      release.countDown()
      delivered.poll(3, TimeUnit.SECONDS) shouldBe "0"
      delivered.poll(3, TimeUnit.SECONDS) shouldBe "2"
      eventuallyTrue(publisher.dropped.get() == 1)
    } finally { release.countDown(); publisher.close() }
  }

  it should "reject oversized payloads and tolerate transport errors without a runtime failure" in {
    val publisher = new BestEffortKafkaPublisher(2, 8, 1000000000L, () => new Transport {
      def send(r: Record, done: Boolean => Unit): Unit = throw new IllegalStateException("offline")
      def close(): Unit = ()
    })
    try {
      publisher.offer(Record("live", "huge", new Array[Byte](9))) shouldBe false
      publisher.offer(record(1)) shouldBe true
      eventuallyTrue(publisher.failed.get() == 1)
      publisher.offer(record(2)) shouldBe true
      eventuallyTrue(publisher.failed.get() == 2)
    } finally publisher.close()
    publisher.offer(record(3)) shouldBe false
    publisher.queued shouldBe (0, 0L)
  }

  it should "stop without joining a blocked publisher or waiting for delivery" in {
    val entered = new CountDownLatch(1)
    val publisher = new BestEffortKafkaPublisher(2, 8, 1000000000L, () => new Transport {
      def send(r: Record, done: Boolean => Unit): Unit = { entered.countDown(); new CountDownLatch(1).await() }
      def close(): Unit = ()
    })
    publisher.offer(record(0)); entered.await(3, TimeUnit.SECONDS) shouldBe true
    val started = System.nanoTime()
    publisher.close()
    (System.nanoTime() - started).nanos should be < 200.millis
  }
}
