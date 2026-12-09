package org.interscity.htc
package core.listener

import core.metrics.system.InfrastructureMetrics

import org.apache.pekko.actor.{Actor, DeadLetter}

/** Subscribes to the Pekko DeadLetter stream and increments the Prometheus counter. Also logs
 * message type for diagnostics when dead letters are persistent.
 */
class DeadLetterListener extends Actor {
  import org.slf4j.LoggerFactory
  private val log = LoggerFactory.getLogger(classOf[DeadLetterListener])

  override def receive: Receive = {
    case dl: DeadLetter =>
      val path = dl.recipient.path
      val recipientType = path.elements.toList match {
        case _ :: "sharding" :: shardRegion :: _ => shardRegion
        case elems                               => elems.lastOption.getOrElse("unknown")
      }
      val messageType = dl.message.getClass.getSimpleName
      InfrastructureMetrics.deadLetters.labels(recipientType, messageType).inc()
      log.debug(
        "Dead letter: msg={} from={} to={}",
        messageType,
        dl.sender.path,
        path
      )
  }
}
