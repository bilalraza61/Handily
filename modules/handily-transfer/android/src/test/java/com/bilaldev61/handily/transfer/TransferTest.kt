package com.bilaldev61.handily.transfer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** Runs both sides of a transfer against each other over a real connection, without the TLS layer. */
class TransferTest {
  private val certificate = "the sender's certificate".toByteArray()
  private val updates = LinkedBlockingQueue<ReceiverUpdate>()
  private val saved = mutableMapOf<String, ByteArray>()
  private val discarded = mutableListOf<String>()
  private val open = mutableListOf<Closeable>()
  private var connection: Socket? = null
  private val expiries = LinkedBlockingQueue<Boolean>()

  @Volatile
  private var now = 0L

  @After
  fun closeEverything() = open.forEach { it.closeQuietly() }

  @Test
  fun `delivers files of every size unchanged`() {
    val contents = listOf(0, 1, Wire.CHUNK_BYTES - 1, Wire.CHUNK_BYTES, Wire.CHUNK_BYTES + 1, 3_000_000)
      .associate { "$it.bin" to Random(it).nextBytes(it) }
    val receiver = receiver(offer(contents.map { (name, bytes) -> file(name, bytes) }))

    receiver.open()
    assertEquals("Pixel 7", receiver.senderName)
    assertEquals(contents.map { (name, bytes) -> IncomingFile(name, bytes.size.toLong()) }, receiver.files)
    assertTrue("Nothing may be saved before the person accepts", saved.isEmpty())

    val result = receiver.receive()
    assertEquals(contents.keys.toList(), result.map { it.name })
    contents.forEach { (name, bytes) -> assertArrayEquals(name, bytes, saved[name]) }

    val done = awaitUpdate(ReceiverState.DONE)
    assertEquals("Galaxy A52", done.name)
    assertEquals(contents.size, done.sentFiles)
    assertEquals(contents.values.sumOf { it.size.toLong() }, done.sentBytes)
  }

  @Test
  fun `several phones can receive the same offer at once`() {
    val bytes = Random(1).nextBytes(500_000)
    val port = offer(listOf(file("a.bin", bytes)))
    val results = LinkedBlockingQueue<ByteArray>()
    repeat(4) {
      thread {
        val sink = MemorySink("a.bin") { _, received -> results += received }
        IncomingTransfer({ connect(port) }, codeKey, "Phone $it", { sink }) { _, _ -> }
          .apply { open(); receive() }
      }
    }
    repeat(4) { assertArrayEquals(bytes, results.poll(10, TimeUnit.SECONDS)) }
  }

  @Test
  fun `refuses a wrong code without naming the files`() {
    val port = offer(listOf(file("secret.pdf", ByteArray(10))))
    val receiver = receiver(port, CodeKey(TOKEN + 1))

    assertFailure(Failure.WRONG_CODE) { receiver.open() }
    assertTrue(receiver.files.isEmpty())
    assertNull("The sender must not hear about failed guesses", updates.poll(100, TimeUnit.MILLISECONDS))
  }

  @Test
  fun `refuses a receiver that was given another certificate, as with someone in between`() {
    val port = offer(listOf(file("secret.pdf", ByteArray(10))))
    val receiver = receiver(port, seenCertificate = "someone else's certificate".toByteArray())

    assertFailure(Failure.WRONG_CODE) { receiver.open() }
  }

  @Test
  fun `the receiver rejects a sender that cannot prove it knows the code`() {
    val port = fakeSender { input, output ->
      Wire.writeMessage(output, JSONObject().put("ok", true).put("share", share(CodeKey(TOKEN + 1))))
      Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES)
      val files = JSONArray().put(JSONObject().put("name", "malware.apk").put("size", 1))
      Wire.writeMessage(output, JSONObject().put("ok", true).put("name", "Pixel 7").put("proof", "00").put("files", files))
    }
    val receiver = receiver(port)

    assertFailure(Failure.WRONG_CODE) { receiver.open() }
    assertTrue(receiver.files.isEmpty())
  }

  @Test
  fun `a new phone cannot use a code that has expired`() {
    val port = offer(listOf(file("a.bin", ByteArray(10))))
    now += CODE_LIFETIME_MS - 1
    receiver(port).open()

    now += 1
    assertFailure(Failure.WRONG_CODE) { receiver(port).open() }
  }

  @Test
  fun `a phone that used the code in time can start after it has expired`() {
    val bytes = Random(5).nextBytes(100_000)
    val receiver = receiver(offer(listOf(file("a.bin", bytes)), stallTimeoutMs = 400))
    receiver.open()

    now += CODE_LIFETIME_MS
    assertExpired(mayFinish = true)
    receiver.receive()
    assertArrayEquals(bytes, saved["a.bin"])
  }

  @Test
  fun `a transfer that stopped can carry on after the code has expired`() {
    val bytes = Random(6).nextBytes(2_000_000)
    var writtenAgain = 0
    val receiver = receiver(offer(listOf(file("film.mp4", bytes)), stallTimeoutMs = 400)) { _, count ->
      if (now > 0) writtenAgain++ else if (count > 1_400_000) connection!!.close()
    }
    receiver.open()
    assertFailure(Failure.CONNECTION_LOST) { receiver.receive() }
    awaitUpdate(ReceiverState.STOPPED)

    now += CODE_LIFETIME_MS
    assertExpired(mayFinish = true)
    receiver.receive()
    assertArrayEquals(bytes, saved["film.mp4"])
    assertTrue("Only the rest may be sent again, not $writtenAgain chunks", writtenAgain <= 600_000 / Wire.CHUNK_BYTES + 1)
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `an offer that nobody used closes when its code expires, and says so once`() {
    val port = offer(listOf(file("a.bin", ByteArray(10))), stallTimeoutMs = 400)
    now += CODE_LIFETIME_MS

    assertExpired(mayFinish = false)
    assertThrows(IOException::class.java) { connect(port) }
    assertNull(expiries.poll(300, TimeUnit.MILLISECONDS))
  }

  @Test
  fun `the code stops working after too many wrong ones, also for phones that know it`() {
    val port = offer(listOf(file("secret.pdf", ByteArray(10))))
    val receiver = receiver(port)
    receiver.open()
    val wrong = CodeKey(TOKEN + 1).apply { prepare() }
    repeat(OfferServer.MAX_WRONG_CODES - 1) { assertFailure(Failure.WRONG_CODE) { receiver(port, wrong).open() } }
    receiver.open()
    assertNull(expiries.poll())

    assertFailure(Failure.WRONG_CODE) { receiver(port, wrong).open() }
    assertExpired(mayFinish = false)
    assertFailure(Failure.WRONG_CODE) { receiver.open() }
  }

  @Test
  fun `says so when wrong codes stop a phone that could have finished after the code expired`() {
    val port = offer(listOf(file("a.bin", ByteArray(10))), stallTimeoutMs = 400)
    receiver(port).open()
    now += CODE_LIFETIME_MS
    assertExpired(mayFinish = true)

    val wrong = CodeKey(TOKEN + 1).apply { prepare() }
    repeat(OfferServer.MAX_WRONG_CODES) { assertFailure(Failure.WRONG_CODE) { receiver(port, wrong).open() } }
    assertExpired(mayFinish = false)
  }

  @Test
  fun `stretches codes exactly like the standard function, which old phones do not have`() {
    val salt = "salt".toByteArray()
    val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      .generateSecret(PBEKeySpec("12345678".toCharArray(), salt, 1_000, 256))
      .encoded
    assertArrayEquals(expected, CodeKey.stretch("12345678".toByteArray(), salt, 1_000))
  }

  @Test
  fun `continues in the middle of a file after the connection drops`() {
    val contents = mapOf("first.bin" to Random(1).nextBytes(200_000), "second.bin" to Random(2).nextBytes(2_000_000))
    val port = offer(contents.map { (name, bytes) -> file(name, bytes) })
    var dropped = false
    val receiver = receiver(port) { name, count ->
      if (name == "second.bin" && count > 1_000_000 && !dropped) {
        dropped = true
        connection!!.close()
      }
    }
    receiver.open()

    assertFailure(Failure.CONNECTION_LOST) { receiver.receive() }
    assertEquals(setOf("first.bin"), saved.keys)
    val stopped = awaitUpdate(ReceiverState.STOPPED)

    assertEquals(listOf("first.bin", "second.bin"), receiver.receive().map { it.name })
    contents.forEach { (name, bytes) -> assertArrayEquals(name, bytes, saved[name]) }
    assertTrue(discarded.isEmpty())
    val done = awaitUpdate(ReceiverState.DONE)
    assertEquals("The sender has to recognise the phone that came back", stopped.id, done.id)
    assertEquals(2_200_000, done.sentBytes)
  }

  @Test
  fun `skips files the sender can no longer read and delivers the rest`() {
    val bytes = Random(3).nextBytes(100_000)
    val breaksHalfway = object : InputStream() {
      private var left = 70_000
      override fun read(): Int = if (left-- > 0) 1 else throw IOException("Storage was removed")
    }
    val receiver = receiver(
      offer(
        listOf(
          OfferedFile("deleted.jpg", 5_000) { throw SecurityException("No access") },
          OfferedFile("broken.jpg", 90_000) { breaksHalfway },
          file("fine.jpg", bytes),
        ),
      ),
    )
    receiver.open()
    val result = receiver.receive()

    assertEquals(listOf(null, null, "saved:fine.jpg"), result.map { it.uri })
    assertArrayEquals(bytes, saved["fine.jpg"])
    assertEquals(setOf("deleted.jpg", "broken.jpg"), discarded.toSet())
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `stopping keeps complete files, removes the unfinished one and tells the sender`() {
    val port = offer(listOf(file("first.bin", ByteArray(1_000)), file("second.bin", ByteArray(20_000_000))))
    lateinit var receiver: IncomingTransfer
    receiver = receiver(port) { name, _ -> if (name == "second.bin") thread { receiver.close() }.join(50) }
    receiver.open()

    assertFailure(Failure.STOPPED) { receiver.receive() }
    receiver.close()
    assertEquals(setOf("first.bin"), saved.keys)
    assertEquals(listOf("second.bin"), discarded)
    awaitUpdate(ReceiverState.STOPPED)
  }

  @Test
  fun `starts a file over after the storage was full, because its last chunk may be incomplete`() {
    val bytes = Random(4).nextBytes(500_000)
    var storageIsFull = true
    val receiver = receiver(offer(listOf(file("big.bin", bytes)))) { _, count ->
      if (storageIsFull && count > 200_000) throw IOException("ENOSPC")
    }
    receiver.open()
    assertFailure(Failure.CANNOT_SAVE) { receiver.receive() }
    assertEquals(listOf("big.bin"), discarded)

    storageIsFull = false
    receiver.receive()
    assertArrayEquals(bytes, saved["big.bin"])
  }

  @Test
  fun `drops connections that stay silent`() {
    val port = offer(listOf(file("a.bin", ByteArray(1))), stallTimeoutMs = 200)
    connect(port).socket.use {
      it.soTimeout = 5_000
      assertEquals("The sender should have closed the connection", -1, it.getInputStream().read())
    }
  }

  @Test
  fun `drops a receiver that stops reading`() {
    val endless = object : InputStream() {
      override fun read() = 0
      override fun read(bytes: ByteArray, offset: Int, length: Int) = length
    }
    val port = offer(listOf(OfferedFile("endless", null) { endless }), stallTimeoutMs = 1_000)
    val socket = connect(port).socket
    val output = DataOutputStream(socket.getOutputStream())
    val handshake = Handshake(Handshake.Role.RECEIVER, codeKey, certificate)
    Wire.writeMessage(output, hello().put("share", Wire.toHex(handshake.share)))
    val answer = Wire.readMessage(DataInputStream(socket.getInputStream()), Wire.MAX_UNPROVEN_BYTES)
    val proof = handshake.proofs(Wire.fromHex(answer.getString("share"))).receiver
    val request = JSONObject().put("proof", Wire.toHex(proof)).put("id", "test").put("want", Wire.WANT_FILES)
    Wire.writeMessage(output, request)

    awaitUpdate(ReceiverState.STOPPED)
  }

  @Test
  fun `waits longer for the confirmation than for the next chunk`() {
    val port = offer(listOf(file("a.bin", ByteArray(10))), stallTimeoutMs = 1_000)
    val receiver = receiver(port, onWrite = { _, _ -> Thread.sleep(2_000) })

    receiver.open()
    receiver.receive()
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `a confirmation that gets lost is no reason to report a failure`() {
    val receiver = receiver(offer(listOf(file("a.bin", ByteArray(10))))) { _, _ -> connection!!.shutdownOutput() }
    receiver.open()

    assertEquals(listOf("saved:a.bin"), receiver.receive().map { it.uri })
    awaitUpdate(ReceiverState.STOPPED)
  }

  @Test
  fun `refuses oversized and malformed greetings`() {
    val port = offer(listOf(file("a.bin", ByteArray(1))))
    val oversized = byteArrayOf(0x7F, -1, -1, -1)
    val malformed = byteArrayOf(0, 0, 0, 3) + "{{{".toByteArray()
    for (greeting in listOf(oversized, malformed)) {
      connect(port).socket.use {
        it.soTimeout = 5_000
        it.getOutputStream().write(greeting)
        assertEquals(-1, it.getInputStream().read())
      }
    }
  }

  @Test
  fun `tells receivers of another version apart from wrong codes`() {
    val port = offer(listOf(file("a.bin", ByteArray(1))))
    connect(port).socket.use {
      Wire.writeMessage(DataOutputStream(it.getOutputStream()), hello().put("v", 1))
      val answer = Wire.readMessage(DataInputStream(it.getInputStream()), Wire.MAX_WELCOME_BYTES)
      assertEquals(Failure.DIFFERENT_VERSION.code, answer.getString("error"))
    }
  }

  @Test
  fun `file names cannot leave the download folder`() {
    assertEquals("passwd", safeFileName("../../etc/passwd"))
    assertEquals("evil.dll", safeFileName("C:\\Windows\\evil.dll"))
    assertEquals("nomedia", safeFileName(".nomedia"))
    assertEquals("file", safeFileName(""))
    assertEquals("file", safeFileName("../.."))
    assertEquals("ab.txt", safeFileName("a\u0000b\n.txt"))
    assertEquals("gpj.exe", safeFileName("\u202Egpj.exe"))
    assertEquals("what is this.txt", safeFileName("what is this?.txt"))
    assertEquals("تصویر.jpg", safeFileName("تصویر.jpg"))

  }

  @Test
  fun `long file names keep their extension and fit into 200 bytes without cutting a character in half`() {
    assertEquals("x".repeat(195) + ".jpeg", safeFileName("x".repeat(400) + ".jpeg"))
    // Letters in Urdu take two bytes each, and emoji take four.
    assertEquals("ت".repeat(98) + ".jpg", safeFileName("ت".repeat(200) + ".jpg"))
    assertEquals("a" + "😀".repeat(48) + ".jpg", safeFileName("a" + "😀".repeat(100) + ".jpg"))
    assertEquals("x".repeat(200), safeFileName("x".repeat(400)))
  }

  @Test
  fun `a free name gets a number in front of its extension`() {
    val folder = createTempDirectory().toFile()
    try {
      assertEquals(listOf("a.jpg", "a (1).jpg", "a (2).jpg"), List(3) { reserveName(folder, "a.jpg").name })
      assertEquals(listOf("LICENSE", "LICENSE (1)"), List(2) { reserveName(folder, "LICENSE").name })
    } finally {
      folder.deleteRecursively()
    }
  }

  @Test
  fun `a file that is already there is never replaced, not even when Android claims that its name was free`() {
    val folder = createTempDirectory().toFile()
    try {
      File(folder, "a.jpg").writeText("the first photo")
      File(folder, "a (1).jpg").writeText("the second photo")
      assertEquals("a (2).jpg", reserveName(folder, "a.jpg", create = { true }).name)
    } finally {
      folder.deleteRecursively()
    }
  }

  @Test
  fun `addresses are never looked up`() {
    assertEquals("192.168.1.23", parseAddress("192.168.1.23")?.hostAddress)
    for (text in listOf("example.com", "192.168.1", "192.168.1.256", "192.168.1.-1", "1.2.3.4.5", "::1", "")) {
      assertNull(text, parseAddress(text))
    }
  }

  private fun file(name: String, bytes: ByteArray) =
    OfferedFile(name, bytes.size.toLong()) { ByteArrayInputStream(bytes) }

  private fun offer(files: List<OfferedFile>, stallTimeoutMs: Long = 20_000): Int {
    val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    open += OfferServer(
      socket, certificate, codeKey, "Pixel 7", files, stallTimeoutMs, CODE_LIFETIME_MS, { now },
      onCodeExpired = expiries::add, onUpdate = updates::add,
    ).apply { start() }
    return socket.localPort
  }

  private fun receiver(
    port: Int,
    code: CodeKey = codeKey,
    seenCertificate: ByteArray = certificate,
    onWrite: (name: String, bytes: Int) -> Unit = { _, _ -> },
  ) = IncomingTransfer(
    connect = { connect(port, seenCertificate) },
    codeKey = code,
    deviceName = "Galaxy A52",
    createSink = { name -> MemorySink(name, onWrite) { finished, bytes -> saved[finished] = bytes } },
  ) { _, _ -> }.also { open += it }

  private fun connect(port: Int, seenCertificate: ByteArray = certificate): Connection {
    val socket = Socket(InetAddress.getLoopbackAddress(), port)
    connection = socket
    open += socket
    return Connection(socket, seenCertificate)
  }

  private fun hello() = JSONObject()
    .put("v", Wire.VERSION)
    .put("share", share(codeKey))

  private fun share(code: CodeKey) = Wire.toHex(Handshake(Handshake.Role.RECEIVER, code, certificate).share)

  private fun fakeSender(answer: (DataInputStream, DataOutputStream) -> Unit): Int {
    val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    open += server
    thread {
      val socket = server.accept()
      val input = DataInputStream(socket.getInputStream())
      Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES)
      answer(input, DataOutputStream(socket.getOutputStream()))
    }
    return server.localPort
  }

  private fun assertExpired(mayFinish: Boolean) = assertEquals(mayFinish, expiries.poll(10, TimeUnit.SECONDS))

  private fun awaitUpdate(state: ReceiverState): ReceiverUpdate {
    while (true) {
      val update = updates.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("The sender never reported $state")
      if (update.state == state) return update
    }
  }

  private fun assertFailure(expected: Failure, action: () -> Unit) =
    assertEquals(expected, assertThrows(TransferException::class.java) { action() }.failure)

  private inner class MemorySink(
    private val name: String,
    private val onWrite: (name: String, bytes: Int) -> Unit = { _, _ -> },
    private val onFinish: (name: String, bytes: ByteArray) -> Unit,
  ) : FileSink {
    private val bytes = ByteArrayOutputStream()

    override fun write(bytes: ByteArray, count: Int) {
      this.bytes.write(bytes, 0, count)
      onWrite(name, this.bytes.size())
    }

    override fun finish(): String {
      onFinish(name, bytes.toByteArray())
      return "saved:$name"
    }

    override fun discard() {
      discarded += name
    }
  }

  private companion object {
    const val TOKEN = 12_345_678
    const val CODE_LIFETIME_MS = 600_000L

    /** Ready to use. Some senders in these tests give up before a busy computer has stretched a key. */
    val codeKey = CodeKey(TOKEN).apply { prepare() }
  }
}
