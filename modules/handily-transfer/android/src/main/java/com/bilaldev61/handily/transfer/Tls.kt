package com.bilaldev61.handily.transfer

import android.annotation.SuppressLint
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal object Tls {
  /** Codes have room for this many ports. See `src/lib/code.ts`. */
  val PORTS = 47600..47615

  /** Phones older than Android 10 only know TLS 1.2. The proofs in [Handshake] protect that one just as well. */
  private val PROTOCOLS = listOf("TLSv1.3", "TLSv1.2")

  private const val READ_TIMEOUT_MS = 20_000

  class Listener(val socket: ServerSocket, val certificate: ByteArray)

  /** Starts listening with a new key and certificate, on every network unless there is an [address]. */
  fun listen(address: InetAddress? = null): Listener {
    val identity = Identity.create()
    val noPassword = CharArray(0) // This key store never leaves the memory.
    val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
      load(null)
      setKeyEntry("offer", identity.key, noPassword, arrayOf(identity.certificate))
    }
    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
      .apply { init(keyStore, noPassword) }
      .keyManagers
    val context = SSLContext.getInstance("TLS").apply { init(keyManagers, null, null) }

    return Listener(bind(context, address), identity.certificate.encoded)
  }

  fun connect(plain: Socket, host: String, port: Int, protocols: List<String> = PROTOCOLS): Connection {
    try {
      val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnySender), null) }
      val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
      socket.enabledProtocols = protocols.filter(socket.supportedProtocols::contains).toTypedArray()
      socket.soTimeout = READ_TIMEOUT_MS
      socket.startHandshake()
      return Connection(socket, socket.session.peerCertificates.first().encoded)
    } catch (e: IOException) {
      plain.closeQuietly()
      throw e
    }
  }

  private fun bind(context: SSLContext, address: InetAddress?): ServerSocket {
    var lastError: BindException? = null
    for (port in PORTS) {
      val socket = context.serverSocketFactory.createServerSocket() as SSLServerSocket
      try {
        socket.enabledProtocols = PROTOCOLS.filter(socket.supportedProtocols::contains).toTypedArray()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(address, port))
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
   * because [Handshake] proves, right after the handshake and before anything is shown or saved, that this very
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
