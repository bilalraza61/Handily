package com.bilaldev61.handily.transfer

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** The encrypted connection. Phones older than Android 10 do not know TLS 1.3, so both versions have to work. */
class TlsTest {
  private val listener = Tls.listen(InetAddress.getLoopbackAddress())

  @After
  fun close() = listener.socket.closeQuietly()

  @Test
  fun `files arrive over TLS 1_3`() = assertArrives("TLSv1.3")

  @Test
  fun `files arrive over TLS 1_2`() = assertArrives("TLSv1.2")

  @Test
  fun `the certificate is signed by its own key and valid whatever the clock says`() {
    val certificate = Identity.create().certificate
    certificate.verify(certificate.publicKey)
    certificate.checkValidity(Date(0))
    certificate.checkValidity(Date(TimeUnit.DAYS.toMillis(365 * 200)))
  }

  @Test
  fun `every offer has a key of its own`() =
    assertNotEquals(Identity.create().certificate.publicKey, Identity.create().certificate.publicKey)

  private fun assertArrives(protocol: String) {
    val bytes = Random(1).nextBytes(1_000_000)
    val folder = createTempDirectory().toFile()
    val downloads = FolderDownloads(File(folder, "Handily"), publish = { it.path }, find = ::File, rename = ::replace)
    val unfinished = UnfinishedTransfers(File(folder, "unfinished"), downloads)
    val file = OfferedFile("film.mp4", bytes.size.toLong()) { ByteArrayInputStream(bytes) }
    val port = listener.socket.localPort
    val used = mutableListOf<String>()

    OfferServer(listener.socket, listener.certificate, CodeKey(1), "Pixel 7", listOf(file)) {}.use { server ->
      server.start()
      val connect = {
        val plain = Socket(InetAddress.getLoopbackAddress(), port)
        Tls.connect(plain, "127.0.0.1", port, listOf(protocol))
          .also { used += (it.socket as SSLSocket).session.protocol }
      }
      IncomingTransfer(connect, CodeKey(1), "Galaxy J5", downloads, unfinished) {}.use {
        it.open()
        it.receive()
      }
    }
    assertArrayEquals(bytes, File(folder, "Handily/film.mp4").readBytes())
    folder.deleteRecursively()
    assertEquals(listOf(protocol, protocol), used)
  }
}
