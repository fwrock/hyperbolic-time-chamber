package org.interscity.htc.model.spatial.walking

import org.interscity.htc.core.change.ChangeSession
import org.interscity.htc.core.modelbinding.GlobalResource
import org.interscity.htc.core.util.json.JsonUtil
import org.interscity.htc.model.spatial.{SpatialTopology, SpatialTopologyDefinition}
import java.nio.file.{Files, Path}

final case class PreparedSpatialTopology(id: String, sha256: String, topology: SpatialTopology)

object SpatialTopologyResources {
  val Role = "spatialTopology"
  val Loader = "spatial-topology"

  /** Invoked by ModelCatalog on the preparation dispatcher, never on a model callback. */
  def load(resource: GlobalResource): PreparedSpatialTopology = {
    require(resource.loader == Loader && resource.sourceType == "json", "spatial topology requires a JSON resource")
    prepare(resource.id, JsonUtil.fromJson[SpatialTopologyDefinition](Files.readString(Path.of(resource.path))))
  }

  def prepare(id: String, definition: SpatialTopologyDefinition): PreparedSpatialTopology =
    PreparedSpatialTopology(id, sha256(definition), SpatialTopology.prepare(definition))

  def select(resource: PreparedSpatialTopology, config: SpatialLinkConfig): SpatialTopology = {
    require(resource.id == config.topologyId, "spatial link refers to a different global topology resource")
    require(resource.sha256 == config.topologySha256, "spatial topology differs from the pinned resource hash")
    resource.topology
  }

  def get(session: ChangeSession, config: SpatialLinkConfig): SpatialTopology = {
    val model = session.modelForNamespace("mobility").getOrElse(
      throw new IllegalArgumentException("physical walking requires the mobility model instance"))
    select(session.resource(model, Role).asInstanceOf[PreparedSpatialTopology], config)
  }

  def sha256(definition: SpatialTopologyDefinition): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(JsonUtil.toJson(definition).getBytes(java.nio.charset.StandardCharsets.UTF_8))
    .map(b => f"${b & 0xff}%02x").mkString

  def main(args: Array[String]): Unit = {
    require(args.length == 1, "Usage: SpatialTopologyResources topology.json")
    val resource = load(GlobalResource("topology", Loader, "json", args(0)))
    println(resource.sha256)
  }
}
