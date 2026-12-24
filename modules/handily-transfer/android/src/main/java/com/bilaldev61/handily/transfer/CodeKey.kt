package com.bilaldev61.handily.transfer

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Lets both phones prove that they know the same code without ever sending it.
 *
 * TLS alone hides the files from people listening in, but the sender's certificate is self-signed, so TLS cannot
 * tell the receiver whose certificate it is looking at. Each proof therefore covers the certificate as well: someone
 * who sits between the phones has to use their own certificate, and a proof made for that one is worthless to the
 * real sender.
 *
 * The code is short enough to type, so the key is stretched with PBKDF2. Trying every code would take far longer
 * than a connection waits for an answer.
 */
internal class CodeKey(token: Int) {
  enum class Role { SENDER, RECEIVER }

  /** Takes a moment to compute, so it waits for the first proof, which is made on a background thread. */
  private val key by lazy {
    val spec = PBEKeySpec(token.toString().toCharArray(), SALT, ITERATIONS, 256)
    val stretched = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    SecretKeySpec(stretched, "HmacSHA256")
  }

  fun proof(role: Role, certificate: ByteArray): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(key)
    mac.update(role.name.toByteArray())
    mac.update(MessageDigest.getInstance("SHA-256").digest(certificate))
    return mac.doFinal().joinToString("") { "%02x".format(it) }
  }

  fun verify(proof: String, role: Role, certificate: ByteArray): Boolean =
    MessageDigest.isEqual(proof.toByteArray(), proof(role, certificate).toByteArray())

  private companion object {
    val SALT = "handily code v1".toByteArray()
    const val ITERATIONS = 150_000
  }
}
