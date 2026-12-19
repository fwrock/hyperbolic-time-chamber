package org.interscity.htc
package core.actor.manager.load

import core.actor.manager.loadbalance.allocation.SpatialAssignment
import core.actor.manager.loadbalance.spatial.{ ConkPartitioner, ConkPlacement }
import core.entity.actor.ActorSimulation
import core.entity.configuration.ActorDataSource
import core.entity.control.loadbalance.SpatialBounds
import core.entity.state.{ BaseState, SpatialNodeState, SpatialPosition, SpatialState }
import core.enumeration.{ CreationTypeEnum, DataSourceTypeEnum }
import core.modifications.ScenarioModifications
import core.modelbinding.InitialWorkloadEstimator
import core.partial.PartialFilter
import core.util.SqliteActorSimulationUtil
import core.util.json.{ JsonStreamingUtil, JsonUtil }
import core.util.str.StringUtil

import java.io.{ BufferedInputStream, FileInputStream }
import java.nio.file.{ Files, Path, StandardOpenOption }
import scala.collection.mutable
import scala.util.Using
import scala.util.control.NonFatal

private[load] object ConkScenario {
  case class Prepared(placement: ConkPlacement, assignments: Vector[SpatialAssignment],
    unresolvedByType: Map[String, Int], nonSpatial: Int, estimateNanos: Long)

  private case class Anchor(id: Long, actorClass: String, position: Option[SpatialPosition])

  def prepare(sources: List[ActorDataSource], members: Vector[String], bounds: SpatialBounds,
    maxDepth: Int, tolerance: Double, estimator: Option[InitialWorkloadEstimator] = None,
    weightReport: Option[Path] = None): Prepared = {
    val stateClasses = mutable.Map.empty[String, Class[?]]
    val nodes = mutable.Map.empty[Long, SpatialPosition]
    val anchors = Vector.newBuilder[Anchor]
    val ids = mutable.Set.empty[Long]
    val unresolved = mutable.Map.empty[String, Int]
    var nonSpatial = 0
    var estimateNanos = 0L

    def scan(consume: (ActorSimulation, Class[?]) => Unit): Unit =
      sources.foreach(source => foreachActor(source) { actor =>
        try {
          val stateType = Option(actor.data.dataType).filter(_.nonEmpty).getOrElse(
            throw new IllegalArgumentException("missing data.dataType"))
          val clazz = stateClasses.getOrElseUpdate(stateType, Class.forName(
            if (stateType.startsWith("org.interscity.htc.")) stateType else s"org.interscity.htc.$stateType",
            false, getClass.getClassLoader))
          require(classOf[BaseState].isAssignableFrom(clazz), s"$stateType is not a simulation state")
          consume(actor, clazz)
        } catch { case NonFatal(error) =>
          throw new IllegalArgumentException(
            s"${source.id}/${actor.typeActor}/${actor.id}: ${error.getMessage}", error)
        }
      })

    scan { (actor, clazz) =>
      if (classOf[SpatialNodeState].isAssignableFrom(clazz)) {
        val node = decode(actor.data.content, clazz).asInstanceOf[SpatialNodeState]
        node.nodeSpatialPosition.foreach(position => nodes(actor.id) = position)
      }
    }
    scan { (actor, clazz) =>
      val actorClass = StringUtil.getModelClassName(actor.typeActor)
      require(ids.add(actor.id), "duplicate sharded entity ID")
      val position = if (classOf[SpatialState].isAssignableFrom(clazz)) {
        val state = decode(actor.data.content, clazz)
        estimator.foreach { current =>
          val started = System.nanoTime()
          current.observe(actor.id, state)
          estimateNanos += System.nanoTime() - started
        }
        val initial = state.asInstanceOf[SpatialState].initialSpatialPosition(nodes.get)
        if (initial.isEmpty) unresolved.updateWith(actorClass)(count => Some(count.getOrElse(0) + 1))
        initial
      } else {
        nonSpatial += 1
        None
      }
      require(position.forall(p => bounds.contains(p.x, p.y)), s"spatial anchor outside CONK bounds: $position")
      anchors += Anchor(actor.id, actorClass, position)
    }

    val entities = anchors.result()
    val started = System.nanoTime()
    val workload = entities.iterator.flatMap(entity => entity.position.map { position =>
      ConkPartitioner.Workload(position.x, position.y, estimator.fold(1.0)(_.weight(entity.id)))
    }).toVector
    estimateNanos += System.nanoTime() - started
    val placement = ConkPlacement(ConkPartitioner.partition(bounds, workload, members.size, maxDepth, tolerance), members)
    weightReport.foreach { file =>
      Using.resource(Files.newBufferedWriter(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) { writer =>
        writer.write("entity_id,actor_class,weight\n")
        entities.iterator.filter(_.position.nonEmpty).zip(workload.iterator).foreach { case (entity, point) =>
          writer.write(s"${entity.id},${entity.actorClass},${point.weight}\n")
        }
      }
    }
    Prepared(placement, entities.map(entity => placement.assignment(entity.id, entity.actorClass, entity.position)),
      unresolved.toMap, nonSpatial, estimateNanos)
  }

  private def decode(content: Any, clazz: Class[?]): BaseState =
    (content match {
      case json: String => JsonUtil.jsonToObject(json, clazz)
      case value => JsonUtil.convertValue(value, clazz.getName)
    }).asInstanceOf[BaseState]

  private def foreachActor(source: ActorDataSource)(consume: ActorSimulation => Unit): Unit = {
    val path = source.dataSource.info("path").asInstanceOf[String]
    def read(records: Iterator[ActorSimulation]): Unit =
      records.flatMap(ScenarioModifications.transform).flatMap(actor => ActorLoadFilter.transform(actor))
        .filter(actor => actor.creationType != CreationTypeEnum.PoolDistributed && PartialFilter.keeps(actor))
        .foreach(consume)

    source.dataSource.sourceType match {
      case DataSourceTypeEnum.json =>
        Using.resource(new BufferedInputStream(new FileInputStream(path))) { stream =>
          val (parser, records) = JsonStreamingUtil.createParser(stream)
          Using.resource(parser)(_ => read(records))
        }
      case DataSourceTypeEnum.sqlite =>
        val (connection, records) = SqliteActorSimulationUtil.openIterator(path)
        Using.resource(connection)(_ => read(records))
    }
  }
}
