package com.bilaldev61.handily.transfer

import android.annotation.SuppressLint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

internal object Tls {
  /** Codes have room for this many ports. See `src/lib/code.ts`. */
  val PORTS = 47600..47615

  private const val KEYSTORE = "AndroidKeyStore"
  private const val KEY_ALIAS = "handily-offer"
  private const val READ_TIMEOUT_MS = 20_000
  private val PROTOCOLS = arrayOf("TLSv1.3")

  class Listener(val socket: ServerSocket, val certificate: ByteArray)

  /** Starts listening with a new certificate, which replaces the one of the previous offer. */
  fun listen(): Listener {
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
    generator.initialize(
      KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
        .setCertificateSubject(X500Principal("CN=Handily"))
        .build(),
    )
    generator.generateKeyPair()

    val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
      .apply { init(keyStore, null) }
      .keyManagers
    val context = SSLContext.getInstance("TLS").apply { init(keyManagers, null, null) }

    return Listener(bind(context), keyStore.getCertificate(KEY_ALIAS).encoded)
  }

  fun connect(plain: Socket, host: String, port: Int): Connection {
    try {
      val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnySender), null) }
      val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
      socket.enabledProtocols = PROTOCOLS
      socket.soTimeout = READ_TIMEOUT_MS
      socket.startHandshake()
      return Connection(socket, socket.session.peerCertificates.first().encoded)
    } catch (e: IOException) {
      plain.closeQuietly()
      throw e
    }
  }

  private fun bind(context: SSLContext): ServerSocket {
    var lastError: BindException? = null
    for (port in PORTS) {
      val socket = context.serverSocketFactory.createServerSocket() as SSLServerSocket
      try {
        socket.enabledProtocols = PROTOCOLS
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(port))
        return socket
      } catch (e: BindException) {
        socket.closeQuietly()
        lastError = e
      }
    }
    throw lastError!!
  }

  /**
   * Accepts the self-signed certificate of any sender, since no authority vouches for a phone. This is only safe
   * because [CodeKey] proves, right after the handshake and before anything is shown or saved, that this very
   * certificate belongs to the phone that showed the code.
   */
  @SuppressLint("CustomX509TrustManager")
  private object AnySender : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
      if (chain.isEmpty()) throw CertificateException("The sender presented no certificate")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
      throw CertificateException("Receivers have no certificates")

    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
  }
}
