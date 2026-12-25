package com.bilaldev61.handily.transfer

import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/** The secret part of a code, in the form that [Handshake] needs. */
internal class CodeKey internal constructor(number: () -> BigInteger) {
  constructor(token: Int) : this({ BigInteger(1, stretch(token.toString().toByteArray(), SALT, ITERATIONS)).mod(P256.ORDER) })

  /** Takes up to a second on a slow phone, so only touch these on a background thread. */
  val number by lazy(number)
  private val receiverMask by lazy { RECEIVER_POINT * this.number }
  private val senderMask by lazy { SENDER_POINT * this.number }

  /** Does the slow part ahead of time. */
  fun prepare() {
    receiverMask
    senderMask
  }

  /** What [role] adds to its share. */
  fun mask(role: Handshake.Role): P256.Point =
    if (role == Handshake.Role.RECEIVER) receiverMask else senderMask

  companion object {
    /** M and N from RFC 9382, section 6. */
    private val RECEIVER_POINT =
      P256.point("886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f", isOdd = false)
    private val SENDER_POINT =
      P256.point("d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49", isOdd = true)

    private const val HMAC = "HmacSHA256"
    private const val ITERATIONS = 50_000
    private val SALT = "handily code v2".toByteArray()

    /**
     * PBKDF2 with HMAC-SHA256 and a key of 256 bits. Android has its own only since version 8, and both phones
     * need the same result. See RFC 8018, section 5.2. A key of this length takes just one block.
     */
    internal fun stretch(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
      val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(password, HMAC)) }
      val block = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
      val result = block.copyOf()
      repeat(iterations - 1) {
        mac.update(block)
        mac.doFinal(block, 0)
        for (i in result.indices) result[i] = result[i] xor block[i]
      }
      return result
    }
  }
}
