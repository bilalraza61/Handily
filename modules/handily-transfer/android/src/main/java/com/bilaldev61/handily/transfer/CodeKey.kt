package com.bilaldev61.handily.transfer

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/**
 * Lets both phones prove that they know the same code without ever sending it.
 *
 * TLS alone hides the files from people listening in, but the sender's certificate is self-signed, so TLS cannot
 * tell the receiver whose certificate it is looking at. Each proof therefore covers the certificate as well: someone
 * who sits between the phones has to use their own certificate, and a proof made for that one is worthless to the
 * real sender.
 *
 * The code is short enough to type, so the key is stretched. Trying every code would take far longer than a
 * connection waits for an answer.
 */
internal class CodeKey(token: Int) {
  enum class Role { SENDER, RECEIVER }

  /** Takes up to a second on a slow phone, so only touch it on a background thread. */
  private val key by lazy { SecretKeySpec(stretch(token.toString().toByteArray(), SALT, ITERATIONS), HMAC) }

  /** Does the slow part ahead of time. */
  fun prepare() {
    key
  }

  fun proof(role: Role, certificate: ByteArray): String {
    val mac = Mac.getInstance(HMAC)
    mac.init(key)
    mac.update(role.name.toByteArray())
    mac.update(MessageDigest.getInstance("SHA-256").digest(certificate))
    return mac.doFinal().joinToString("") { "%02x".format(it) }
  }

  fun verify(proof: String, role: Role, certificate: ByteArray): Boolean =
    MessageDigest.isEqual(proof.toByteArray(), proof(role, certificate).toByteArray())

  companion object {
    private const val HMAC = "HmacSHA256"
    private const val ITERATIONS = 50_000
    private val SALT = "handily code v1".toByteArray()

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
