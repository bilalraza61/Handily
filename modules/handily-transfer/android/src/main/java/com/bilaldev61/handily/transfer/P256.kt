package com.bilaldev61.handily.transfer

import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom

/**
 * Arithmetic on the elliptic curve P-256. Android has the curve too, but does not let apps add points, which
 * [Handshake] needs.
 *
 * The numbers are not handled in constant time, but every multiplication goes through the same steps, and the only
 * ones that involve the code run once per offer, before anyone can measure them.
 */
internal object P256 {
  private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
  private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
  private val THREE = BigInteger.valueOf(3)
  private const val COORDINATE_BYTES = 32

  /** How many points there are. */
  val ORDER = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)

  val GENERATOR = Point(
    BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16),
    BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16),
  )

  data class Point(val x: BigInteger, val y: BigInteger) {
    operator fun plus(other: Point): Point = add(Jacobian(x, y, BigInteger.ONE), other).toPoint()

    operator fun minus(other: Point): Point = this + Point(other.x, P - other.y)

    /** [factor] has to be in 1 until [ORDER]. */
    operator fun times(factor: BigInteger): Point {
      // Adding the order changes nothing about the result, but gives every factor the same length.
      var bits = factor + ORDER
      if (bits.bitLength() <= ORDER.bitLength()) bits += ORDER
      var result = Jacobian(x, y, BigInteger.ONE)
      for (bit in bits.bitLength() - 2 downTo 0) {
        result = double(result)
        val sum = add(result, this)
        if (bits.testBit(bit)) result = sum
      }
      return result.toPoint()
    }

    /** The uncompressed format of SEC 1. */
    fun encode(): ByteArray = byteArrayOf(4) + toBytes(x) + toBytes(y)
  }

  /** Reads a point from the other phone. Points that are not on the curve could give secrets away. */
  fun decode(bytes: ByteArray): Point {
    if (bytes.size != 1 + 2 * COORDINATE_BYTES || bytes[0] != 4.toByte()) throw IOException("Not a point")
    val x = BigInteger(1, bytes.copyOfRange(1, 1 + COORDINATE_BYTES))
    val y = BigInteger(1, bytes.copyOfRange(1 + COORDINATE_BYTES, bytes.size))
    if (x >= P || y >= P || y * y % P != ySquared(x)) throw IOException("The point is not on the curve")
    return Point(x, y)
  }

  /** The point at [x] whose y is odd or even. */
  fun point(x: String, isOdd: Boolean): Point {
    val number = BigInteger(x, 16)
    val y = ySquared(number).modPow((P + BigInteger.ONE).shiftRight(2), P)
    return Point(number, if (y.testBit(0) == isOdd) y else P - y)
  }

  fun randomFactor(random: SecureRandom = SecureRandom()): BigInteger {
    while (true) {
      val factor = BigInteger(ORDER.bitLength(), random)
      if (factor.signum() > 0 && factor < ORDER) return factor
    }
  }

  fun toBytes(number: BigInteger): ByteArray {
    val bytes = number.toByteArray() // One byte longer when the first bit is set, and shorter for small numbers.
    val result = ByteArray(COORDINATE_BYTES)
    val count = minOf(bytes.size, COORDINATE_BYTES)
    bytes.copyInto(result, COORDINATE_BYTES - count, bytes.size - count)
    return result
  }

  private fun ySquared(x: BigInteger) = (x * x * x - THREE * x + B).mod(P)

  /** Stands for the point (x / z², y / z³), which saves a slow division in every step. z is 0 at infinity. */
  private class Jacobian(val x: BigInteger, val y: BigInteger, val z: BigInteger) {
    fun toPoint(): Point {
      if (z.signum() == 0) throw IOException("The point is at infinity")
      val inverse = z.modInverse(P)
      val square = inverse * inverse % P
      return Point(x * square % P, y * square % P * inverse % P)
    }
  }

  private fun double(a: Jacobian): Jacobian {
    val delta = a.z * a.z % P
    val gamma = a.y * a.y % P
    val beta = a.x * gamma % P
    val alpha = THREE * (a.x - delta) * (a.x + delta) % P
    val x = (alpha * alpha - beta.shiftLeft(3)).mod(P)
    val y = (alpha * (beta.shiftLeft(2) - x) - (gamma * gamma).shiftLeft(3)).mod(P)
    return Jacobian(x, y, (a.y * a.z).shiftLeft(1).mod(P))
  }

  private fun add(a: Jacobian, b: Point): Jacobian {
    if (a.z.signum() == 0) return Jacobian(b.x, b.y, BigInteger.ONE)
    val zSquared = a.z * a.z % P
    val h = (b.x * zSquared - a.x).mod(P)
    val r = (b.y * zSquared % P * a.z - a.y).mod(P)
    if (h.signum() == 0) return if (r.signum() == 0) double(a) else Jacobian(a.x, a.y, BigInteger.ZERO)
    val hSquared = h * h % P
    val hCubed = hSquared * h % P
    val v = a.x * hSquared % P
    val x = (r * r - hCubed - v.shiftLeft(1)).mod(P)
    val y = (r * (v - x) - a.y * hCubed).mod(P)
    return Jacobian(x, y, a.z * h % P)
  }
}
