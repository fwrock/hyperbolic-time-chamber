package org.interscity.htc.core.shared

import org.interscity.htc.core.util.json.JsonUtil
import java.util.concurrent.ConcurrentHashMap

trait SharedCodec[A] {
  def schemaId: String
  def encode(value: A): String
  def decode(json: String): A
}

object SharedCodec {
  private val mapper = new com.fasterxml.jackson.databind.ObjectMapper()
    .registerModule(com.fasterxml.jackson.module.scala.DefaultScalaModule)
    .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
  private def javaType(m: Manifest[?]): com.fasterxml.jackson.databind.JavaType = {
    val factory = mapper.getTypeFactory
    if (m.runtimeClass.isArray && m.typeArguments.nonEmpty) factory.constructArrayType(javaType(m.typeArguments.head))
    else if (m.typeArguments.nonEmpty) factory.constructParametricType(m.runtimeClass, m.typeArguments.map(javaType).toArray*)
    else factory.constructType(m.runtimeClass)
  }

  def json[A: Manifest](id: String): SharedCodec[A] = {
    require(id.nonEmpty, "shared data needs a versioned schema identifier")
    val valueType = javaType(summon[Manifest[A]])
    new SharedCodec[A] {
      val schemaId = id
      def encode(value: A): String = mapper.writeValueAsString(value)
      def decode(json: String): A = mapper.readValue[A](json, valueType)
    }
  }
}

final case class SharedKey[A](domain: String, name: String, codec: SharedCodec[A]) {
  require(domain.nonEmpty && name.nonEmpty && codec.schemaId.nonEmpty)
}

final case class SharedValue[A](value: A, publisherId: String, version: Long, simulationTick: Long)

/** A deletion remains a versioned value on the wire, including in compacted Kafka topics. */
final case class SharedUpdate(runId: String, domain: String, key: String, schemaId: String,
  publisherId: String, version: Long, simulationTick: Long, payload: Option[String]) {
  require(List(runId, domain, key, schemaId, publisherId).forall(s => s.nonEmpty && s.length <= 256))
  require(version > 0 && simulationTick >= 0)
  def recordKey: String = JsonUtil.toJson(List(runId, domain, key))
}

private[shared] final class SharedReplica(val runId: String) {
  private val values = new ConcurrentHashMap[(String, String), SharedUpdate]()

  def latest(domain: String, key: String): Option[SharedUpdate] = Option(values.get(domain -> key))

  def check(update: SharedUpdate): Unit = {
    require(update.runId == runId, "shared update belongs to another execution")
    latest(update.domain, update.key).foreach { old =>
      require(old.publisherId == update.publisherId, "shared key has another publisher")
      require(old.schemaId == update.schemaId, "shared key changed schema")
      require(old.version != update.version || old == update, "conflicting shared updates have the same version")
    }
  }

  def apply(update: SharedUpdate): Unit = synchronized {
    if (update.runId == runId) {
      check(update)
      values.compute(update.domain -> update.key, (_, old) =>
        if (old == null || update.version > old.version) update else old)
    }
  }

  def get[A](key: SharedKey[A]): Option[SharedValue[A]] = latest(key.domain, key.name).flatMap { entry =>
    require(entry.schemaId == key.codec.schemaId, "shared key requested with another schema")
    entry.payload.map(p => SharedValue(key.codec.decode(p), entry.publisherId, entry.version, entry.simulationTick))
  }

  def clear(): Unit = synchronized { values.clear() }
}
