package org.interscity.htc
package core.actor.manager.load

import java.nio.file.Files
import org.scalatest.funsuite.AnyFunSuite

class BetweennessWeightsSpec extends AnyFunSuite {
  test("reads offline scores with separate node and link factors and a unit floor") {
    val file = Files.createTempFile("conk-betweenness-", ".json")
    try {
      Files.writeString(file, """{
        "format": "htc-conk-betweenness-v1",
        "normalization": "mean-per-kind",
        "nodes": {"1": 0.0, "2": 1.75},
        "links": {"9007199254740993": 2.0}
      }""")
      val estimator = BetweennessWeights.read(file, nodeFactor = 2.0, linkFactor = 3.0)
      assert(estimator.weight(1L) == 1.0)
      assert(estimator.weight(2L) == 4.5)
      assert(estimator.weight(9007199254740993L) == 7.0)
      assert(estimator.weight(99L) == 1.0)
    } finally Files.deleteIfExists(file)
  }

  test("rejects malformed, negative and overlapping score maps") {
    val file = Files.createTempFile("conk-betweenness-invalid-", ".json")
    try {
      for (linkValue <- Vector("-1.0", "\"2.0\"", "2.0")) {
        Files.writeString(file, s"""{
          "format": "htc-conk-betweenness-v1",
          "normalization": "mean-per-kind",
          "nodes": {"1": 0.0},
          "links": {"1": $linkValue}
        }""")
        intercept[IllegalArgumentException] {
          BetweennessWeights.read(file, nodeFactor = 1.0, linkFactor = 1.0)
        }
      }
    } finally Files.deleteIfExists(file)
  }
}
