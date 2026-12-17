package org.interscity.htc.model.civil.entity.state

enum CivilAdhesionKind:
  case Scheduled, Probability, Model, Never

/** Urban participation policy, independent of the behavior at the protest site. */
final case class CivilAdhesionConfig(
  kind: CivilAdhesionKind,
  @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentAs = classOf[java.lang.Double])
  probabilityPerEvaluation: Option[Double] = None,
  seed: Long = 0L
) {
  require(probabilityPerEvaluation.forall(p => p.isFinite && p >= 0 && p <= 1),
    "adhesion probability must be finite and in [0,1]")
  require((kind == CivilAdhesionKind.Probability) == probabilityPerEvaluation.nonEmpty,
    "only Probability adhesion requires probabilityPerEvaluation")
}
