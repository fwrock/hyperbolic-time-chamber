package org.interscity.htc.model.civil.support

object CivilRandom {
  def mixed(seed: Long): Long = {
    var value = seed + 0x9e3779b97f4a7c15L
    value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L
    value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL
    value ^ (value >>> 31)
  }
  def unit(seed: Long): Double = (mixed(seed) >>> 11).toDouble / 9007199254740992.0
  def duration(seed: Long, minimum: Long, maximum: Long): Long = {
    require(minimum >= 1 && maximum >= minimum, "invalid jail duration range")
    minimum + java.lang.Long.remainderUnsigned(mixed(seed), maximum - minimum + 1L)
  }
  def durationIncludingZero(seed: Long, minimum: Long, maximum: Long): Long = {
    require(minimum >= 0 && maximum >= minimum, "invalid Lemos jail duration range")
    val unsigned = BigInt(java.lang.Long.toUnsignedString(mixed(seed)))
    (BigInt(minimum) + unsigned % (BigInt(maximum) - minimum + 1)).toLong
  }
}
