package org.interscity.htc
package core.actor.manager.load.strategy

import org.apache.pekko.actor.ActorRef
import core.util.IdUtil

import org.interscity.htc.core.entity.actor.properties.Properties
import org.interscity.htc.core.modifications.ScenarioModifications
import org.interscity.htc.core.partial.PartialFilter
import org.interscity.htc.core.entity.actor.{ ActorSimulation, ActorSimulationCreation }
import org.interscity.htc.core.entity.configuration.ActorDataSource
import org.interscity.htc.core.entity.event.control.load.*
import org.interscity.htc.core.enumeration.CreationTypeEnum.PoolDistributed
import com.fasterxml.jackson.core.JsonParser
import org.interscity.htc.core.util.json.JsonStreamingUtil

import java.io.{ BufferedInputStream, File, FileInputStream, InputStream }
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.{ ExecutionContext, Future }
import scala.util.{ Failure, Success }

class JsonLoadData(private val properties: Properties)
    extends LoadDataStrategy(properties = properties) {

  private implicit def ec: ExecutionContext =
    context.system.dispatchers.lookup("pekko.actor.io-dispatcher")

  private var managerRef: ActorRef = _
  private var creatorRef: ActorRef = _
  private var creatorPoolRef: ActorRef = _

  private var currentInputStream: InputStream = _
  private var currentIterator: Iterator[ActorSimulation] = _
  private var sourceFilePath: String = _

  private val CHUNK_SIZE = 100
  private val CREATE_EVENT_MAX_ACTORS = 25
  private val activeBatches = mutable.Set[String]()
  private var totalLoadedActors = 0L
  private var sourceClassType: String = _
  private var sourceId: String = _
  private val creators = mutable.Set[ActorRef]()

  override def handleEvent: Receive = {
    case event: LoadDataSourceEvent => load(event)
    case StartLoadingFile           => openFileAndStart()
    case ProcessNextChunk           => readNextChunkAsync()
    case ChunkLoaded(data)          => sendBatch(data)
    case CloseAndFinish             => finishLoading()
    case event: FinishCreationEvent => handleFinishCreation(event)
  }

  override protected def load(event: LoadDataSourceEvent): Unit = {
    this.managerRef = event.managerRef
    this.creatorRef = event.creatorRef
    this.creatorPoolRef = event.creatorPoolRef
    load(event.actorDataSource)
  }

  override protected def load(source: ActorDataSource): Unit = {
    this.sourceClassType = source.classType
    this.sourceId = source.id
    this.sourceFilePath = source.dataSource.info("path").asInstanceOf[String]

    self ! StartLoadingFile
  }

  private def openFileAndStart(): Unit = {
    logInfo(s"Opening file: $sourceFilePath")

    Future {
      val is = new BufferedInputStream(new FileInputStream(new File(sourceFilePath)))
      val (parser, iterator) = JsonStreamingUtil.createParser(is)
      (is, iterator)
    }.onComplete {
      case Success((is, iterator)) =>
        this.synchronized {
          currentInputStream = is
          currentIterator = iterator
        }
        self ! ProcessNextChunk

      case Failure(e) =>
        logError(s"Fatal error to open $sourceFilePath", e)
        self ! CloseAndFinish
    }
  }

  private def readNextChunkAsync(): Unit =
    Future {
      this.synchronized {
        if (currentIterator != null && currentIterator.hasNext) {
          currentIterator.take(CHUNK_SIZE).toList
        } else {
          List.empty
        }
      }
    }.onComplete {
      case Success(actors) =>
        if (actors.nonEmpty) {
          self ! ChunkLoaded(actors)
        } else {
          self ! CloseAndFinish
        }
      case Failure(e) =>
        logError("Error of  I/O in JSON reading", e)
        self ! CloseAndFinish
    }

  private def sendBatch(read: List[ActorSimulation]): Unit = {
    val actors = scala.util.Try(PartialFilter.filter(core.actor.manager.load.ActorLoadFilter(ScenarioModifications(read)))) match {
      case scala.util.Success(records) => records
      case scala.util.Failure(error) =>
        managerRef ! ScenarioPreflightValidationFailedEvent(core.entity.event.control.load.ScenarioLoadError(
          s"Load filter ($sourceId): ${error.getMessage}"))
        selfDestruct()
        return
    }
    totalLoadedActors += actors.size

    val actorsToCreate = actors.map(
      actor =>
        ActorSimulationCreation(
          resourceId = IdUtil.format(sourceId),
          actor = actor.copy(id = actor.id)
        )
    )

    val (poolDistributed, loadBalanced) =
      actorsToCreate.partition(_.actor.creationType == PoolDistributed)

    if (loadBalanced.nonEmpty) {
      creators.add(creatorRef)
      loadBalanced.grouped(CREATE_EVENT_MAX_ACTORS).foreach {
        group =>
          val batchId = UUID.randomUUID().toString
          activeBatches.add(batchId)
          creatorRef ! CreateActorsEvent(id = batchId, actors = group, actorRef = self)
      }
    }

    if (poolDistributed.nonEmpty) {
      creators.add(creatorPoolRef)
      poolDistributed.grouped(CREATE_EVENT_MAX_ACTORS).foreach {
        group =>
          val batchId = UUID.randomUUID().toString
          activeBatches.add(batchId)
          creatorPoolRef ! CreateActorsEvent(id = batchId, actors = group, actorRef = self)
      }
    }

    if (activeBatches.isEmpty) {
      self ! ProcessNextChunk
    }
  }

  private def handleFinishCreation(event: FinishCreationEvent): Unit = {
    activeBatches.remove(event.batchId)

    if (activeBatches.isEmpty) {
      self ! ProcessNextChunk
    }
  }

  private def finishLoading(): Unit = {
    logInfo(s"End of file, size: $totalLoadedActors")

    if (currentInputStream != null) {
      try currentInputStream.close()
      catch { case _: Exception => }
      currentInputStream = null
      currentIterator = null
    }

    managerRef ! FinishLoadDataEvent(
      actorRef = self,
      amount = totalLoadedActors,
      actorClassType = sourceClassType,
      creators = creators
    )
  }

  override def postStop(): Unit = {
    if (currentInputStream != null) {
      try currentInputStream.close()
      catch { case _: Exception => }
    }
    super.postStop()
  }
}
