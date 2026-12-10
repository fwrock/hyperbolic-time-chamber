package org.interscity.htc.model.mobility.util

import org.interscity.htc.core.api.{ ApiConfigRegistry, SimulatorSettingsRegistry }
import org.interscity.htc.model.mobility.collections.{ CompactAltBuilder, CompactGraph, CompactLandmarkIndex, Graph, LandmarkSelection, LoadedGraphData, SCCIndex }
import org.interscity.htc.model.mobility.collections.graph.{ ContractionHierarchiesIndex, LandmarkIndex }
import org.interscity.htc.model.mobility.entity.state.model.{ EdgeGraph, NodeGraph }
import scala.util.{ Failure, Success }

object CityMapUtil {

  val nodeGraphIdExtractor: NodeGraph => Long = (node: NodeGraph) => node.id

  val edgeGraphIdExtractor: EdgeGraph => Long = (edgeLabel: EdgeGraph) => edgeLabel.id

  @volatile private var preparedResourcePath: Option[String] = None

  def prepareGlobalResource(path: String): AnyRef = synchronized {
    val normalized = java.nio.file.Path.of(path).toAbsolutePath.normalize().toString
    require(preparedResourcePath.forall(_ == normalized), "CityMapUtil is pinned to one road network per JVM")
    preparedResourcePath = Some(normalized)
    require(java.nio.file.Path.of(cityMapFilePath).toAbsolutePath.normalize().toString == normalized,
      "CityMapUtil already initialized with another road network; restart the JVM to replace it")
    cityMap
  }

  private lazy val cityMapFilePath: String =
    preparedResourcePath.orElse(scenarioCityMapFile)
      .orElse(SimulatorSettingsRegistry.get("htc.mobility.city-map-file"))
      .orElse(sys.env.get("HTC_MOBILITY_CITY_MAP_FILE"))
      .getOrElse("city_map.json")

  /** City map path declared by the currently loaded scenario (`simulation.json`'s `cityMapFile`
    * field). The REST API stores the chosen scenario in [[ApiConfigRegistry]] on
    * `POST /api/v1/scenarios/{name}/load`, so this is the authoritative per-scenario source. It
    * takes priority over `htc.mobility.city-map-file` / `HTC_MOBILITY_CITY_MAP_FILE`, which are
    * legacy single-scenario fallbacks that go stale when a different scenario is loaded from the
    * UI (previously this made the engine warm up the wrong city map, so every Person failed its
    * walking-route lookups).
    */
  private def scenarioCityMapFile: Option[String] =
    ApiConfigRegistry.get.flatMap(_.cityMapFile)

  private lazy val loadedCityData: LoadedGraphData[NodeGraph, Long, Double, EdgeGraph] =
    (
      if (cityMapFilePath.endsWith(".db")) {
        Graph.loadFromSqliteFile(cityMapFilePath)
      } else {
        Graph.loadFromJsonFile[NodeGraph, Long, Double, EdgeGraph](
          cityMapFilePath,
          nodeGraphIdExtractor,
          edgeGraphIdExtractor,
          0.0
        )
      }
    ) match {
      case Success(data) =>
        println("Mapa da cidade carregado com sucesso.")
        data
      case Failure(e) =>
        System.err.println(s"Falha crítica ao carregar o mapa da cidade: ${e.getMessage}")
        e.printStackTrace()
        throw new IllegalStateException("Não foi possível carregar os dados do mapa da cidade.", e)
    }

  lazy val cityMap: Graph[NodeGraph, Double, EdgeGraph] = loadedCityData.graph
  lazy val nodesById: Map[Long, NodeGraph] = loadedCityData.nodesById
  lazy val edgeLabelsById: Map[Long, EdgeGraph] = loadedCityData.edgeLabelsById

  private lazy val enablePedestrianRouting: Boolean =
    SimulatorSettingsRegistry
      .get("htc.mobility.enable-pedestrian-routing")
      .orElse(sys.env.get("HTC_MOBILITY_ENABLE_PEDESTRIAN_ROUTING"))
      .flatMap(s => scala.util.Try(s.toBoolean).toOption)
      .getOrElse(scenarioMayWalk)

  /** Default when the setting is absent: build the pedestrian indexes only if the scenario has a
    * walking actor. Any failure to read the scenario keeps the previous behavior (build them); a wrong
    * skip is never incorrect, since the pedestrian accessors still build lazily on first use.
    */
  private def scenarioMayWalk: Boolean =
    scala.util.Try(org.interscity.htc.core.util.SimulationUtil.loadSimulationConfig().actorsDataSources.map(_.classType))
      .map(PedestrianDemand.mayWalk)
      .getOrElse(true)

  private lazy val enableCH: Boolean =
    SimulatorSettingsRegistry
      .get("htc.mobility.enable-ch")
      .orElse(sys.env.get("HTC_MOBILITY_ENABLE_CH"))
      .flatMap(s => scala.util.Try(s.toBoolean).toOption)
      .getOrElse(false)

  /** Number of landmarks for the ALT index (configurable via htc.mobility.landmark-count). */
  private lazy val landmarkCount: Int =
    SimulatorSettingsRegistry
      .get("htc.mobility.landmark-count")
      .orElse(sys.env.get("HTC_MOBILITY_LANDMARK_COUNT"))
      .flatMap(s => scala.util.Try(s.toInt).toOption)
      .getOrElse(16)

  /** `compact` builds the vehicle ALT index on the CSR graph; `map` keeps the legacy Map-based builder. */
  private lazy val landmarkBuilder: String =
    SimulatorSettingsRegistry
      .get("htc.mobility.landmark-builder")
      .orElse(sys.env.get("HTC_MOBILITY_LANDMARK_BUILDER"))
      .map(_.trim.toLowerCase)
      .getOrElse("compact")

  private lazy val landmarkSelection: LandmarkSelection =
    LandmarkSelection.parse(
      SimulatorSettingsRegistry
        .get("htc.mobility.landmark-selection")
        .orElse(sys.env.get("HTC_MOBILITY_LANDMARK_SELECTION"))
        .getOrElse("weighted")
    )

  private lazy val landmarkThreads: Int =
    SimulatorSettingsRegistry
      .get("htc.mobility.landmark-threads")
      .orElse(sys.env.get("HTC_MOBILITY_LANDMARK_THREADS"))
      .flatMap(s => scala.util.Try(s.toInt).toOption)
      .filter(_ > 0)
      .getOrElse(CompactAltBuilder.defaultThreads)


  /** Compact CSR representation of the city graph.
    *
    * Built once from [[loadedCityData]] without changing the JSON-loading pipeline.
    * Uses flat primitive arrays (no boxing) and ThreadLocal scratch buffers to eliminate
    * GC pressure during A* searches. See [[CompactGraph]] for details.
    */
  lazy val compactGraph: CompactGraph = {
    println(s"[CityMapUtil] Building CompactGraph (CSR)...")
    val t0 = System.currentTimeMillis()
    val cg = CompactGraph.fromLoaded(loadedCityData)
    println(s"[CityMapUtil] CompactGraph ready in ${System.currentTimeMillis() - t0}ms (${cg.n} nodes)")
    cg
  }

  /** SCC condensation reachability index for the vehicle graph.
    *
    * Built lazily on first access (or eagerly during [[warmUp]]).
    * O(1) canReach queries after construction.
    */
  lazy val sccIndex: SCCIndex = {
    println(s"[CityMapUtil] Building SCC condensation index...")
    val t0  = System.currentTimeMillis()
    val idx = SCCIndex.fromCompactGraph(compactGraph)
    println(
      s"[CityMapUtil] SCC index ready in ${System.currentTimeMillis() - t0}ms " +
        s"(${idx.numSCCs} SCCs for ${compactGraph.n} nodes)"
    )
    idx
  }

  /** SCC condensation reachability index for the pedestrian (undirected) graph.
    *
    * For an undirected graph every SCC is a connected component, so this check
    * eliminates disconnected islands before walking A*.
    */
  def sccIndexPedestrian: SCCIndex = {
    val current = _sccIndexPedestrian
    if (current != null) current
    else
      synchronized {
        if (_sccIndexPedestrian == null) {
          println(s"[CityMapUtil] Building pedestrian SCC condensation index...")
          val t0 = System.currentTimeMillis()
          _sccIndexPedestrian = SCCIndex.fromCompactGraph(compactGraphPedestrian)
          println(
            s"[CityMapUtil] Pedestrian SCC index ready in ${System.currentTimeMillis() - t0}ms " +
              s"(${_sccIndexPedestrian.numSCCs} SCCs)"
          )
        }
        _sccIndexPedestrian
      }
  }

  /** Pre-computed Contraction Hierarchies index (static). Built once at first access. Use
    * [[getOrRebuildCHIndex]] for traffic-aware rebuilds.
    */
  lazy val chIndex: ContractionHierarchiesIndex[NodeGraph, Double, EdgeGraph] =
    cityMap.buildContractionHierarchies

  @volatile private var _altIndex: LandmarkIndex[NodeGraph, Double, EdgeGraph] = null
  @volatile private var _altIndexPedestrian: LandmarkIndex[NodeGraph, Double, EdgeGraph] = null
  @volatile private var _pedestrianCityMap: Graph[NodeGraph, Double, EdgeGraph] = null
  @volatile private var _compactGraphPedestrian: CompactGraph = null
  @volatile private var _compactAltIndex: CompactLandmarkIndex = null
  @volatile private var _compactAltIndexPedestrian: CompactLandmarkIndex = null
  @volatile private var _sccIndexPedestrian: SCCIndex = null

  /** Pre-computed ALT (A* + Landmarks + Triangle inequality) index.
    *
    * Built on first access. Released by [[releaseTransientIndexes]] once the
    * compact version is built — calling this after release will rebuild it.
    */
  def altIndex: LandmarkIndex[NodeGraph, Double, EdgeGraph] = {
    val current = _altIndex
    if (current != null) current
    else
      synchronized {
        if (_altIndex == null) {
          println(s"[CityMapUtil] Building ALT landmark index ($landmarkCount landmarks)...")
          val t0 = System.currentTimeMillis()
          _altIndex = LandmarkIndex.build(cityMap, landmarkCount)
          println(s"[CityMapUtil] ALT index ready in ${System.currentTimeMillis() - t0}ms")
        }
        _altIndex
      }
  }

  /** Compact array-based ALT index for zero-allocation heuristic evaluation.
    *
    * Translates the `Map[NodeGraph, Double]` landmark distances from [[altIndex]] into flat
    * `Array[Array[Double]]` indexed by [[CompactGraph]] Int node index.
    */
  def compactAltIndex: CompactLandmarkIndex = {
    val current = _compactAltIndex
    if (current != null) current
    else
      synchronized {
        if (_compactAltIndex == null) {
          _compactAltIndex = cachedLandmarks("routing.alt.vehicle", compactGraph) {
            if (landmarkBuilder == "map")
              CompactLandmarkIndex.fromLandmarkIndex(
                altIndex,
                compactGraph.nodeIndex,
                nodeGraphIdExtractor,
                compactGraph.n
              )
            else CompactAltBuilder.build(compactGraph, landmarkCount, landmarkSelection, landmarkThreads)
          }
        }
        _compactAltIndex
      }
  }

  private def cachedLandmarks(id: String, graph: CompactGraph, builderSensitive: Boolean = false)(compute: => CompactLandmarkIndex): CompactLandmarkIndex = {
    val cache = org.interscity.htc.core.cache.CalculationCache
    val settings = cache.configured
    // Avoid hashing when this calculation has not been selected for persistence.
    if (!settings.exists(_.entries.contains(id))) compute
    else {
      // `weighted` reproduces the legacy vehicle landmarks exactly, so those entries stay
      // interchangeable; the pedestrian graph orders its nodes differently in the legacy builder.
      val selectionTag = if (landmarkSelection == LandmarkSelection.Hops) "|selection=hops" else ""
      val builderTag   = if (builderSensitive) s"|builder=$landmarkBuilder" else ""
      val base = graph.staticFingerprint(landmarkCount)
      // The cache key must stay a bare SHA-256; tags are folded in by hashing, not appended.
      // Untagged keys are left unchanged so existing vehicle entries remain valid.
      val tags = selectionTag + builderTag
      val key  = if (tags.isEmpty) base else cache.fingerprint { out => out.writeUTF(base); out.writeUTF(tags) }
      cache.getOrCompute(settings, id, 1, key, CompactLandmarkIndex.codec(graph.n, landmarkCount))(compute)
    }
  }

  /** Undirected CompactGraph for pedestrian routing.
    *
    * Built only when pedestrian routing is enabled (default: true). Set
    * `htc.mobility.enable-pedestrian-routing=false` for vehicular-only scenarios.
    */
  def compactGraphPedestrian: CompactGraph = {
    val current = _compactGraphPedestrian
    if (current != null) current
    else
      synchronized {
        if (_compactGraphPedestrian == null) {
          println(s"[CityMapUtil] Building pedestrian CompactGraph (undirected CSR)...")
          val t0 = System.currentTimeMillis()
          _compactGraphPedestrian = CompactGraph.fromLoadedBidirectional(loadedCityData)
          println(s"[CityMapUtil] Pedestrian CompactGraph ready in ${System.currentTimeMillis() - t0}ms")
        }
        _compactGraphPedestrian
      }
  }

  /** Undirected Graph for pedestrian routing — same as [[cityMap]] but with every edge
    * duplicated in the reverse direction so ALT landmarks are computed on the correct graph.
    *
    * Released by [[releaseTransientIndexes]] after [[altIndexPedestrian]] is built.
    */
  def pedestrianCityMap: Graph[NodeGraph, Double, EdgeGraph] = {
    val current = _pedestrianCityMap
    if (current != null) current
    else
      synchronized {
        if (_pedestrianCityMap == null) {
          println(s"[CityMapUtil] Building pedestrian Graph (objects)...")
          val t0 = System.currentTimeMillis()
          val walkable = cityMap.filterEdgeLabels(_.sidewalk.enabled)
          _pedestrianCityMap = walkable.edges.foldLeft(walkable) { (g, e) =>
            g.addEdge(e.target, e.source, e.weight, e.label)
          }
          println(s"[CityMapUtil] Pedestrian Graph ready in ${System.currentTimeMillis() - t0}ms")
        }
        _pedestrianCityMap
      }
  }

  /** ALT landmark index built on the undirected [[pedestrianCityMap]].
    * Released by [[releaseTransientIndexes]] after [[compactAltIndexPedestrian]] is built.
    */
  def altIndexPedestrian: LandmarkIndex[NodeGraph, Double, EdgeGraph] = {
    val current = _altIndexPedestrian
    if (current != null) current
    else
      synchronized {
        if (_altIndexPedestrian == null) {
          println(s"[CityMapUtil] Building pedestrian ALT landmark index ($landmarkCount landmarks)...")
          val t0 = System.currentTimeMillis()
          _altIndexPedestrian = LandmarkIndex.build(pedestrianCityMap, landmarkCount)
          println(s"[CityMapUtil] Pedestrian ALT index ready in ${System.currentTimeMillis() - t0}ms")
        }
        _altIndexPedestrian
      }
  }

  /** Compact array-based ALT index for zero-allocation pedestrian heuristic evaluation. */
  def compactAltIndexPedestrian: CompactLandmarkIndex = {
    val current = _compactAltIndexPedestrian
    if (current != null) current
    else
      synchronized {
        if (_compactAltIndexPedestrian == null) {
          _compactAltIndexPedestrian = cachedLandmarks("routing.alt.pedestrian", compactGraphPedestrian, builderSensitive = true) {
            if (landmarkBuilder == "map")
              CompactLandmarkIndex.fromLandmarkIndex(
                altIndexPedestrian,
                compactGraphPedestrian.nodeIndex,
                nodeGraphIdExtractor,
                compactGraphPedestrian.n
              )
            else CompactAltBuilder.build(compactGraphPedestrian, landmarkCount, landmarkSelection, landmarkThreads)
          }
        }
        _compactAltIndexPedestrian
      }
  }

  /** Releases transient (Map-based) indexes that are no longer needed once their compact
    * array-based counterparts have been built.
    *
    *   - `altIndex`            (kept by `compactAltIndex`)
    *   - `altIndexPedestrian`  (kept by `compactAltIndexPedestrian`)
    *   - `pedestrianCityMap`   (only needed to build `altIndexPedestrian`)
    *
    * Safe to call multiple times. After release, re-accessing any of these will rebuild
    * them on demand. Called automatically at the end of [[warmUp]].
    */
  def releaseTransientIndexes(): Unit = synchronized {
    val freed = scala.collection.mutable.ListBuffer[String]()
    if (_altIndex != null) { _altIndex = null; freed += "altIndex" }
    if (_altIndexPedestrian != null) { _altIndexPedestrian = null; freed += "altIndexPedestrian" }
    if (_pedestrianCityMap != null) { _pedestrianCityMap = null; freed += "pedestrianCityMap" }
    if (freed.nonEmpty) {
      println(s"[CityMapUtil] Released transient indexes: ${freed.mkString(", ")} — suggesting GC")
      System.gc()
    }
  }

  /** Static weights indexed by link ID — used for blocked-link threshold checks. */
  lazy val staticWeightsByLinkId: Map[Long, Double] =
    cityMap.edges
      .map(
        e => e.label.id -> e.weight
      )
      .toMap

  private val _adaptiveCHIndex =
    new java.util.concurrent.atomic.AtomicReference[
      ContractionHierarchiesIndex[NodeGraph, Double, EdgeGraph]
    ](null)

  @volatile private var _lastRebuildTick: Int = -1

  private val _rebuildLock = new Object()

  /** Returns the CH index, rebuilding it if the [[CHRebuildPolicy]] is triggered.
    *
    * Rebuild is triggered when '''either''' condition is met:
    *   - `currentTick` is one of the `policy.scheduledTicks` (and hasn't been rebuilt this tick)
    *   - Any link's dynamic weight exceeds `staticWeight × policy.blockThresholdFactor`
    *
    * Thread-safe: only one thread rebuilds at a time; all others receive the previous (still valid)
    * index immediately while the rebuild runs.
    *
    * @param currentTick
    *   Current global simulation tick.
    * @param policy
    *   Rebuild policy — defaults to [[CHRebuildPolicy.fromConfig]].
    */
  def getOrRebuildCHIndex(
    currentTick: Int,
    policy: CHRebuildPolicy = CHRebuildPolicy.fromConfig
  ): ContractionHierarchiesIndex[NodeGraph, Double, EdgeGraph] = {
    val current = _adaptiveCHIndex.get()
    val scheduledNow =
      policy.scheduledTicks.contains(currentTick) && currentTick != _lastRebuildTick
    val blocked = hasBlockedLinks(policy.blockThresholdFactor)

    if (current == null || scheduledNow || blocked) {
      _rebuildLock.synchronized {
        val c2 = _adaptiveCHIndex.get()
        val scheduled2 =
          policy.scheduledTicks.contains(currentTick) && currentTick != _lastRebuildTick
        val blocked2 = c2 == null || hasBlockedLinks(policy.blockThresholdFactor)
        if (c2 == null || scheduled2 || blocked2) {
          val reason =
            if (c2 == null) "first-use"
            else if (scheduled2) s"scheduled tick $currentTick"
            else "blocked link detected"
          println(
            s"[CityMapUtil] Rebuilding adaptive CH index at tick $currentTick ($reason) — nodes=${nodesById.size}, edges=${cityMap.edges.size}"
          )
          val t0 = System.currentTimeMillis()
          val newIndex = cityMap.buildContractionHierarchies
          val elapsed = System.currentTimeMillis() - t0
          println(
            s"[CityMapUtil] CH rebuild complete in ${elapsed}ms (shortcuts=${newIndex.shortcuts.size})"
          )
          _adaptiveCHIndex.set(newIndex)
          _lastRebuildTick = currentTick
          newIndex
        } else c2
      }
    } else current
  }

  /** Returns true if any link's dynamic weight exceeds `staticWeight × factor`. Uses `exists` so it
    * short-circuits on the first blocked link found.
    */
  private def hasBlockedLinks(thresholdFactor: Double): Boolean =
    staticWeightsByLinkId.exists {
      case (linkId, staticWeight) =>
        DynamicWeightCache.getWeight(linkId, staticWeight) > staticWeight * thresholdFactor
    }

  /** Pre-builds compact graph and ALT landmark indexes (vehicle, plus pedestrian when enabled)
    * so the first routing call on this JVM doesn't pay the ~150s initialization cost.
    *
    * Called by [[WarmUpWorker]] on every cluster node before simulation ticks start.
    * Does NOT build the CH index — that is handled lazily by [[getOrRebuildCHIndex]].
    *
    * After warmup, releases the transient (Map-based) indexes whose data has been folded
    * into the compact array-based versions. This frees a substantial amount of heap
    * (often several GBs on city-scale graphs).
    */
  def warmUp(): Unit = {
    println(
      s"[CityMapUtil] Warming up routing indexes (${nodesById.size} nodes, " +
        s"pedestrian=$enablePedestrianRouting, ch=$enableCH)..."
    )
    val t0 = System.currentTimeMillis()

    // Vehicle graph (directed) — always required by calcRouteCompact.
    val _cg  = compactGraph
    val _cai = compactAltIndex
    val _sci = sccIndex   // O(1) reachability check; built once here

    // Pedestrian graph (undirected) — only if Person actors will walk.
    if (enablePedestrianRouting) {
      val _cgp  = compactGraphPedestrian
      val _caip = compactAltIndexPedestrian
      val _scip = sccIndexPedestrian
    } else {
      println(
        "[CityMapUtil] Pedestrian routing disabled (htc.mobility.enable-pedestrian-routing=false)" +
          " — skipping pedestrian indexes."
      )
    }

    // Optional: CH for calcRouteCH* (off by default since production routing uses calcRouteCompact).
    if (enableCH) {
      val _ch = chIndex
      println(s"[CityMapUtil] CH index pre-built (${_ch.shortcuts.size} shortcuts).")
    }

    println(s"[CityMapUtil] Warm-up complete in ${System.currentTimeMillis() - t0}ms")

    // Free Map-based intermediate structures whose data is now in the compact arrays.
    releaseTransientIndexes()
  }

  def printMapStats(): Unit = {
    println(s"Nós carregados: ${nodesById.size}")
    println(s"Labels de Arestas (EdgeGraphs) carregados: ${edgeLabelsById.size}")
    println(s"Total de arestas no grafo: ${cityMap.edges.size}")
  }
}
