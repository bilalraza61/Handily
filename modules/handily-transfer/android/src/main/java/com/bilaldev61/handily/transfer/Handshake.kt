package com.bilaldev61.handily.transfer

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Lets both phones prove that they know the same code, without giving anyone else a chance to work the code out.
 * This is SPAKE2 from RFC 9382, with P-256, SHA-256, HKDF and HMAC. Use a new one for every connection.
 *
 * TLS alone hides the files from people listening in, but the sender's certificate is self-signed, so TLS cannot
 * tell the receiver whose certificate it is looking at. The proofs therefore cover the certificate as well: someone
 * who sits between the phones has to use their own certificate, and then the proofs do not match.
 *
 * The code is short enough to type, so a computer could try all of them. That is why neither phone may send
 * anything that a guess can be checked against. Here, every guess takes a new connection to one of the phones.
 */
internal class Handshake(
  private val role: Role,
  private val code: CodeKey,
  private val certificate: ByteArray,
  private val names: Pair<String, String> = "receiver" to "sender",
  private val secret: BigInteger = P256.randomFactor(),
) {
  enum class Role { RECEIVER, SENDER }

  class Proofs(val receiver: ByteArray, val sender: ByteArray)

  /** What the other phone needs from this one. It says nothing about the code. */
  val share: ByteArray by lazy { (P256.GENERATOR * secret + code.mask(role)).encode() }

  /** What each side has to send to prove that it knows the code. */
  fun proofs(otherShare: ByteArray): Proofs {
    val otherRole = if (role == Role.RECEIVER) Role.SENDER else Role.RECEIVER
    val shared = (P256.decode(otherShare) - code.mask(otherRole)) * secret
    val shares = if (role == Role.RECEIVER) listOf(share, otherShare) else listOf(otherShare, share)

    val hash = MessageDigest.getInstance("SHA-256")
    val parts = listOf(names.first.toByteArray(), names.second.toByteArray()) + shares +
      listOf(shared.encode(), P256.toBytes(code.number))
    val transcript = parts.fold(ByteArray(0)) { all, part -> all + length(part) + part }
    val secrets = hash.digest(transcript)

    // The first half is a key that this app has no use for, because TLS does the encryption.
    val extracted = hmac(ByteArray(32), secrets.copyOfRange(16, 32))
    val keys = hmac(extracted, "ConfirmationKeys".toByteArray() + certificate + 1)
    return Proofs(
      receiver = hmac(keys.copyOfRange(0, 16), transcript),
      sender = hmac(keys.copyOfRange(16, 32), transcript),
    )
  }

  private fun length(part: ByteArray): ByteArray =
    ByteBuffer.allocate(Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(part.size.toLong()).array()

  private fun hmac(key: ByteArray, message: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(message)
}
