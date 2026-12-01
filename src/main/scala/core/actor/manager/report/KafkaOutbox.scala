package org.interscity.htc
package core.actor.manager.report

import java.nio.file.{ Files, Path }
import java.sql.{ Connection, DriverManager }
import scala.util.Using

/** Durable handoff between a report sink and an independently restarted Kafka publisher. */
final class KafkaOutbox(val path: Path) {
  import KafkaOutbox.*
  private lazy val writerReady: Unit = initialize()

  private def connection(): Connection = {
    Files.createDirectories(path.toAbsolutePath.getParent)
    val c = DriverManager.getConnection(s"jdbc:sqlite:${path.toAbsolutePath}")
    try {
      Using.resource(c.createStatement()) { s =>
        s.execute("PRAGMA busy_timeout=10000")
        s.execute("PRAGMA synchronous=FULL")
      }
      c
    } catch { case e: Throwable => c.close(); throw e }
  }

  /** Called by the writer before exposing this database to the relay. */
  def initialize(): Unit = Using.resource(connection()) { c =>
    Using.resource(c.createStatement()) { s =>
      s.execute("PRAGMA auto_vacuum=INCREMENTAL")
      s.execute("PRAGMA journal_mode=WAL")
      s.execute("CREATE TABLE IF NOT EXISTS events (sequence INTEGER PRIMARY KEY AUTOINCREMENT, topic TEXT NOT NULL, event_key TEXT NOT NULL, payload BLOB NOT NULL)")
      s.execute("CREATE TABLE IF NOT EXISTS queue_state (id INTEGER PRIMARY KEY CHECK(id=1), pending_events INTEGER NOT NULL, pending_bytes INTEGER NOT NULL)")
      s.execute("INSERT OR IGNORE INTO queue_state VALUES (1,0,0)")
    }
  }

  private def transaction[A](f: Connection => A): A = Using.resource(connection()) { c =>
    c.setAutoCommit(false)
    try { val value = f(c); c.commit(); value }
    catch { case e: Throwable => c.rollback(); throw e }
  }

  def append(events: Vector[Record]): Unit = {
    writerReady
    transaction { c =>
      Using.resource(c.prepareStatement("INSERT INTO events(topic,event_key,payload) VALUES (?,?,?)")) { s =>
        events.foreach { e =>
          require(e.payload != null && e.topic.nonEmpty, "invalid Kafka outbox record")
          s.setString(1, e.topic); s.setString(2, e.key); s.setBytes(3, e.payload); s.addBatch()
        }
        s.executeBatch()
      }
      Using.resource(c.prepareStatement("UPDATE queue_state SET pending_events=pending_events+?, pending_bytes=pending_bytes+? WHERE id=1")) { s =>
        s.setLong(1, events.size.toLong); s.setLong(2, events.map(_.payload.length.toLong).sum); s.executeUpdate()
      }
    }
  }

  /** A closed read transaction never pins the WAL while waiting for the broker. */
  def pending(limit: Int, maxBytes: Long): Vector[Stored] = {
    require(limit > 0 && maxBytes > 0)
    Using.resource(connection()) { c =>
      Using.resource(c.prepareStatement("SELECT sequence,topic,event_key,payload FROM events ORDER BY sequence LIMIT ?")) { s =>
        s.setInt(1, limit)
        Using.resource(s.executeQuery()) { rows =>
          val result = Vector.newBuilder[Stored]
          var bytes = 0L
          var count = 0
          var reading = true
          while (reading && bytes < maxBytes && rows.next()) {
            val payload = rows.getBytes(4)
            if (count > 0 && bytes + payload.length > maxBytes) reading = false
            else {
              result += Stored(rows.getLong(1), Record(rows.getString(2), rows.getString(3), payload))
              bytes += payload.length
              count += 1
            }
          }
          result.result()
        }
      }
    }
  }

  /** Only a fully broker-acknowledged prefix may be reclaimed. */
  def acknowledge(through: Long): Unit = {
    transaction { c =>
      // Acquire the write lock before reading the prefix. A SELECT followed by DELETE
      // can fail with SQLITE_BUSY_SNAPSHOT when the engine commits between the two.
      val (count, bytes) = Using.resource(c.prepareStatement("DELETE FROM events WHERE sequence<=? RETURNING LENGTH(payload)")) { s =>
        s.setLong(1, through)
        Using.resource(s.executeQuery()) { r =>
          var count, bytes = 0L
          while (r.next()) { count += 1; bytes += r.getLong(1) }
          (count, bytes)
        }
      }
      Using.resource(c.prepareStatement("UPDATE queue_state SET pending_events=pending_events-?, pending_bytes=pending_bytes-? WHERE id=1")) { s =>
        s.setLong(1, count); s.setLong(2, bytes); s.executeUpdate()
      }
    }
    Using.resource(connection()) { c => Using.resource(c.createStatement())(_.execute("PRAGMA incremental_vacuum(256)")) }
  }

  def size: (Long, Long) = Using.resource(connection()) { c =>
    Using.resource(c.createStatement()) { s =>
      Using.resource(s.executeQuery("SELECT pending_events,pending_bytes FROM queue_state WHERE id=1")) { r =>
        require(r.next(), "missing outbox metadata"); (r.getLong(1), r.getLong(2))
      }
    }
  }
}

object KafkaOutbox {
  final case class Record(topic: String, key: String, payload: Array[Byte])
  final case class Stored(sequence: Long, record: Record)
}
