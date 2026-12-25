package com.bilaldev61.handily.transfer

import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec

/**
 * A key made for one offer, and a certificate signed with that same key. Both exist only in memory.
 *
 * The Android Keystore could make them too. But it is slow on cheap phones, and old versions of it fail in languages
 * that have their own digits, such as Persian.
 */
internal class Identity private constructor(val key: PrivateKey, val certificate: X509Certificate) {
  companion object {
    fun create(): Identity {
      val pair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
      }
      val content = sequence(SERIAL_NUMBER, ECDSA_WITH_SHA256, NAME, VALIDITY, NAME, pair.public.encoded)
      val signature = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(content)
        sign()
      }
      val encoded = sequence(content, ECDSA_WITH_SHA256, element(BIT_STRING, byteArrayOf(0), signature))
      val certificate = CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream())
      return Identity(pair.private, certificate as X509Certificate)
    }

    // What follows is the part of DER, the binary format of certificates, that this one needs. See RFC 5280.

    private const val INTEGER = 0x02
    private const val BIT_STRING = 0x03
    private const val OBJECT_ID = 0x06
    private const val UTF8_STRING = 0x0C
    private const val UTC_TIME = 0x17
    private const val GENERALIZED_TIME = 0x18
    private const val SEQUENCE = 0x30
    private const val SET = 0x31

    private val SERIAL_NUMBER = element(INTEGER, byteArrayOf(1))
    private val ECDSA_WITH_SHA256 =
      sequence(element(OBJECT_ID, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)))
    private val COMMON_NAME = element(OBJECT_ID, byteArrayOf(0x55, 0x04, 0x03))
    private val NAME = sequence(element(SET, sequence(COMMON_NAME, element(UTF8_STRING, "Handily".toByteArray()))))

    /** Always valid, because the clock of a phone can be wrong. */
    private val VALIDITY = sequence(
      element(UTC_TIME, "700101000000Z".toByteArray()),
      element(GENERALIZED_TIME, "99991231235959Z".toByteArray()),
    )

    private fun sequence(vararg parts: ByteArray) = element(SEQUENCE, *parts)

    private fun element(tag: Int, vararg parts: ByteArray): ByteArray {
      val size = parts.sumOf { it.size }
      val header = when {
        size < 0x80 -> byteArrayOf(tag.toByte(), size.toByte())
        size < 0x100 -> byteArrayOf(tag.toByte(), 0x81.toByte(), size.toByte())
        else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (size shr 8).toByte(), size.toByte())
      }
      return parts.fold(header) { bytes, part -> bytes + part }
    }
  }
}
