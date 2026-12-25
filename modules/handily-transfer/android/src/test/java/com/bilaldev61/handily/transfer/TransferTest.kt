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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** Renames like Android does. */
internal fun replace(from: File, to: File): Boolean {
  Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
  return true
}

/** Runs both sides of a transfer against each other over a real connection, without the TLS layer. */
class TransferTest {
  private val certificate = "the sender's certificate".toByteArray()
  private val updates = LinkedBlockingQueue<ReceiverUpdate>()
  private val folder = createTempDirectory().toFile()
  private val downloads = FakeDownloads()
  private val saved get() = downloads.saved
  private val discarded get() = downloads.discarded
  private var days = 0L
  private val unfinished = UnfinishedTransfers(folder, downloads) { System.currentTimeMillis() + TimeUnit.DAYS.toMillis(days) }
  private val open = mutableListOf<Closeable>()
  private var connection: Socket? = null
  private val expiries = LinkedBlockingQueue<Boolean>()

  @Volatile
  private var now = 0L

  @After
  fun closeEverything() {
    open.forEach { it.closeQuietly() }
    folder.deleteRecursively()
  }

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
        val downloads = FakeDownloads()
        val notes = UnfinishedTransfers(File(folder, "phone $it"), downloads)
        IncomingTransfer({ connect(port) }, codeKey, "Phone $it", downloads, notes) {}.apply { open(); receive() }
        results += downloads.saved.getValue("a.bin")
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

  /** Stops a transfer in the middle of film.mp4, after 1.4 of its 2 MB. Everything before that is complete. */
  private fun stopHalfway(files: List<OfferedFile>) {
    val receiver = receiver(offer(files)) { name, count ->
      if (name == "film.mp4" && count > 1_400_000) connection!!.close()
    }
    receiver.open()
    assertFailure(Failure.CONNECTION_LOST) { receiver.receive() }
    receiver.close()
    downloads.onWrite = { _, _ -> }
    updates.clear()
  }

  /** Counts the bytes that are written from now on. */
  private fun countWritten(action: () -> Unit): Int {
    val last = mutableMapOf<String, Int>()
    var total = 0
    downloads.parts.values.forEach { last["film.mp4"] = it.size() }
    downloads.onWrite = { name, count ->
      total += count - (last[name]?.takeIf { it < count } ?: 0)
      last[name] = count
    }
    action()
    return total
  }

  @Test
  fun `another transfer with a new code goes on where the last one stopped`() {
    val photo = Random(20).nextBytes(9_000_000)
    val film = Random(21).nextBytes(2_000_000)
    val offered = listOf(file("photo.jpg", photo), file("film.mp4", film), file("last.txt", ByteArray(10)))
    stopHalfway(offered)
    val kept = unfinished.all().single().receivedBytes

    val receiver = receiver(offer(offered))
    receiver.open()
    assertEquals(kept, receiver.keptBytes)
    assertEquals(11_000_010 - kept, receiver.missingBytes)
    val written = countWritten { assertEquals(3, receiver.receive().size) }
    assertEquals(11_000_010 - kept, written.toLong())
    assertArrayEquals(photo, saved["photo.jpg"])
    assertArrayEquals(film, saved["film.mp4"])
    assertEquals(11_000_010, awaitUpdate(ReceiverState.DONE).sentBytes)
    assertTrue(unfinished.all().isEmpty())
    assertTrue(downloads.parts.isEmpty())
  }

  @Test
  fun `goes on even if other files are on offer besides, in another order`() {
    val film = Random(22).nextBytes(2_000_000)
    stopHalfway(listOf(file("a.txt", ByteArray(5)), file("film.mp4", film)))

    val receiver = receiver(offer(listOf(file("new.txt", ByteArray(7)), file("film.mp4", film))))
    receiver.open()
    val written = countWritten { receiver.receive() }
    assertTrue("$written", written < 700_000)
    assertArrayEquals(film, saved["film.mp4"])
    assertEquals("What only the old transfer needs stays complete", 5, saved["a.txt"]!!.size)
  }

  @Test
  fun `a file that changed in the meantime is not mixed up with the old one`() {
    val film = Random(23).nextBytes(2_000_000)
    stopHalfway(listOf(file("a.bin", ByteArray(1_000)), file("film.mp4", film)))

    val other = Random(24).nextBytes(2_000_000)
    val otherA = Random(25).nextBytes(1_000)
    val receiver = receiver(offer(listOf(file("a.bin", otherA), file("film.mp4", other))))
    receiver.open()
    assertEquals(2, receiver.receive().size)
    assertArrayEquals(other, saved["film.mp4"])
    assertArrayEquals(otherA, saved["a.bin"])
    assertEquals(2_001_000, awaitUpdate(ReceiverState.DONE).sentBytes)
  }

  @Test
  fun `only a changed ending is sent again`() {
    val film = Random(26).nextBytes(12_000_000)
    val receiver = receiver(offer(listOf(file("film.mp4", film)))) { _, count ->
      if (count > 10_000_000) connection!!.close()
    }
    receiver.open()
    assertFailure(Failure.CONNECTION_LOST) { receiver.receive() }
    receiver.close()

    val changed = film.copyOf().also { it[9_000_000]++ }
    val next = receiver(offer(listOf(file("film.mp4", changed))))
    next.open()
    next.receive()
    assertArrayEquals(changed, saved["film.mp4"])
  }

  @Test
  fun `the parts can be deleted between looking and saving`() {
    val film = Random(27).nextBytes(2_000_000)
    val offered = listOf(file("film.mp4", film))
    stopHalfway(offered)
    val receiver = receiver(offer(offered))
    receiver.open()
    assertTrue(receiver.keptBytes > 0)
    downloads.parts.clear()
    receiver.receive()
    assertArrayEquals(film, saved["film.mp4"])
  }

  @Test
  fun `a file that is already here counts even if the sender can no longer read it`() {
    val photo = Random(28).nextBytes(50_000)
    val film = Random(29).nextBytes(2_000_000)
    stopHalfway(listOf(file("photo.jpg", photo), file("film.mp4", film)))

    val gone = { throw SecurityException("No access") }
    val receiver = receiver(offer(listOf(OfferedFile("photo.jpg", 50_000, gone), OfferedFile("film.mp4", 2_000_000, gone))))
    receiver.open()
    assertEquals(listOf("saved:0", null), receiver.receive().map { it.uri })
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `can stop again and again without losing anything`() {
    val film = Random(30).nextBytes(20_000_000)
    val offered = listOf(file("film.mp4", film))
    var limit = 4_300_000
    repeat(4) {
      val receiver = receiver(offer(offered)) { _, count -> if (count > limit) connection!!.close() }
      receiver.open()
      assertFailure(Failure.CONNECTION_LOST) { receiver.receive() }
      receiver.close()
      assertTrue(unfinished.all().single().receivedBytes > limit)
      limit += 4_300_000
    }
    val receiver = receiver(offer(offered))
    receiver.open()
    receiver.receive()
    assertArrayEquals(film, saved["film.mp4"])
  }

  @Test
  fun `reconnects by itself and says so`() {
    val film = Random(31).nextBytes(2_000_000)
    val progress = mutableListOf<Progress>()
    var drops = 0
    val port = offer(listOf(file("film.mp4", film)))
    val receiver = receiver(port, patienceMs = 60_000, onProgress = { progress += it }) { _, count ->
      if (count > 600_000 * (drops + 1) && drops < 2) {
        drops++
        connection!!.close()
      }
    }
    receiver.open()
    receiver.receive()
    assertArrayEquals(film, saved["film.mp4"])
    assertEquals(2, progress.count { !it.isConnected })
    assertTrue("The progress may never go back", progress.zipWithNext().all { (a, b) -> a.bytes <= b.bytes })
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `stops trying to reconnect when the person has had enough`() {
    val port = offer(listOf(file("film.mp4", ByteArray(2_000_000))))
    lateinit var receiver: IncomingTransfer
    receiver = receiver(port, patienceMs = 60_000, onProgress = { if (!it.isConnected) thread { receiver.close() } }) {
      _, count -> if (count > 600_000) connection!!.close()
    }
    receiver.open()
    val start = System.nanoTime()
    assertFailure(Failure.STOPPED) { receiver.receive() }
    assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2))
  }

  @Test
  fun `does not keep trying when the other phone has closed the offer`() {
    val port = offer(listOf(file("film.mp4", ByteArray(2_000_000))))
    var isGone = false
    downloads.onWrite = { _, count ->
      if (count > 600_000) {
        isGone = true
        connection!!.close()
      }
    }
    val receiver = IncomingTransfer(
      connect = { if (isGone) throw NobodyThereException(IOException("refused")) else connect(port) },
      codeKey, "Galaxy A52", downloads, unfinished,
    ) {}
    receiver.open()
    assertFailure(Failure.UNREACHABLE) { receiver.receive() }
  }

  @Test
  fun `a phone that comes back replaces its old connection`() {
    val slow = object : InputStream() {
      private var left = 200
      override fun read() = throw UnsupportedOperationException()
      override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (left-- == 0) return -1
        Thread.sleep(10)
        return length
      }
    }
    val port = offer(listOf(OfferedFile("film.mp4", null) { slow }))
    val (first, second) = List(2) { ask(port, id = "same") }
    awaitUpdate(ReceiverState.RECEIVING)
    // The old one hears that it is over, and nobody is told that this phone stopped.
    assertThrows(IOException::class.java) { while (first.read() >= 0) Unit; throw IOException("closed") }
    second.close()
    awaitUpdate(ReceiverState.STOPPED)
    assertNull(updates.poll(300, TimeUnit.MILLISECONDS))
  }

  @Test
  fun `works with a sender that cannot compare`() {
    val film = Random(32).nextBytes(2_000_000)
    stopHalfway(listOf(file("film.mp4", film)))
    val requests = LinkedBlockingQueue<JSONObject>()
    val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).also { open += it }
    thread {
      repeat(2) {
        server.accept().use { socket ->
          val input = DataInputStream(socket.getInputStream())
          val output = DataOutputStream(socket.getOutputStream())
          val hello = Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES)
          val handshake = Handshake(Handshake.Role.SENDER, codeKey, certificate)
          val proof = Wire.toHex(handshake.proofs(Wire.fromHex(hello.getString("share"))).sender)
          Wire.writeMessage(output, JSONObject().put("ok", true).put("share", Wire.toHex(handshake.share)))
          val request = Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES).also { requests += it }
          val list = JSONArray().put(JSONObject().put("name", "film.mp4").put("size", film.size))
          Wire.writeMessage(output, JSONObject().put("ok", true).put("name", "Old").put("proof", proof).put("files", list))
          if (request.getString("want") == Wire.WANT_FILES) {
            film.toList().chunked(Wire.CHUNK_BYTES).forEach { output.writeInt(it.size); output.write(it.toByteArray()) }
            output.writeInt(Wire.END_OF_FILE)
            input.readInt()
          }
        }
      }
    }
    val receiver = receiver(server.localPort)
    receiver.open()
    assertEquals(0, receiver.keptBytes)
    receiver.receive()
    assertArrayEquals(film, saved["film.mp4"])
    assertFalse(requests.any { it.optBoolean("compare") })
  }

  @Test
  fun `forgets unfinished transfers after a week`() {
    stopHalfway(listOf(file("film.mp4", ByteArray(2_000_000))))
    days = 6
    unfinished.clean()
    assertEquals(1, unfinished.all().size)
    days = 8
    assertTrue(unfinished.all().isEmpty())
    unfinished.clean()
    assertTrue(downloads.parts.isEmpty())
    assertTrue(folder.listFiles()!!.isEmpty())
  }

  @Test
  fun `deletes the parts of a transfer that the person removed, and only those`() {
    stopHalfway(listOf(file("film.mp4", ByteArray(2_000_000))))
    val first = unfinished.all().single().id
    stopHalfway(listOf(file("film.mp4", ByteArray(2_100_000))))
    assertEquals(2, downloads.parts.size)
    unfinished.delete(first)
    unfinished.clean()
    assertEquals(1, downloads.parts.size)
    assertEquals(2_100_000L, unfinished.all().single().files.single().size)
  }

  @Test
  fun `survives notes that broke off in the middle of a line`() {
    stopHalfway(listOf(file("a.bin", ByteArray(5)), file("film.mp4", ByteArray(2_000_000))))
    folder.listFiles()!!.single().appendText("{\"file\":1,\"ur")
    assertEquals(setOf(1), unfinished.all().single().parts.keys)
  }

  @Test
  fun `remembers nothing about a transfer that never got anywhere`() {
    val receiver = receiver(offer(listOf(file("film.mp4", ByteArray(2_000_000)))))
    receiver.open()
    connectionLimit = 0
    assertFailure(Failure.UNREACHABLE) { receiver.receive() }
    receiver.close()
    assertTrue(folder.listFiles()!!.isEmpty())
  }

  @Test
  fun `parts in a folder go on where they stopped and stay hidden until they are complete`() {
    val inFolder = FolderDownloads(File(folder, "downloads"), { "uri:${it.name}" }, { File(folder, "downloads/${it.drop(4)}") }, ::replace)
    val sink = inFolder.create("film.mp4").apply { write("0123456789".toByteArray(), 10); pause() }
    assertEquals(10L, inFolder.size(sink.location))
    assertTrue(File(sink.location).name.startsWith("."))

    val uri = inFolder.reopen(sink.location, "film.mp4", 7).run { write("abc".toByteArray(), 3); finish() }
    assertEquals("uri:film.mp4", uri)
    assertEquals("0123456abc", inFolder.read(uri).reader().readText())
    assertNull(inFolder.size(sink.location))

    val kept = inFolder.create("b").apply { pause() }
    val other = inFolder.create("c").apply { pause() }
    inFolder.deleteUnfinished(setOf(kept.location))
    assertEquals(0L, inFolder.size(kept.location))
    assertNull(inFolder.size(other.location))
    assertEquals(10L, inFolder.size(uri))
    assertThrows(IOException::class.java) { inFolder.reopen(other.location, "c", 0) }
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

    assertEquals(listOf(null, null, "saved:0"), result.map { it.uri })
    assertArrayEquals(bytes, saved["fine.jpg"])
    assertEquals(setOf("deleted.jpg", "broken.jpg"), discarded.toSet())
    awaitUpdate(ReceiverState.DONE)
  }

  @Test
  fun `stopping keeps complete files, hides the unfinished one and tells the sender`() {
    val port = offer(listOf(file("first.bin", ByteArray(1_000)), file("second.bin", ByteArray(20_000_000))))
    lateinit var receiver: IncomingTransfer
    receiver = receiver(port) { name, _ -> if (name == "second.bin") thread { receiver.close() }.join(50) }
    receiver.open()

    assertFailure(Failure.STOPPED) { receiver.receive() }
    receiver.close()
    assertEquals(setOf("first.bin"), saved.keys)
    assertEquals(1, downloads.parts.size)
    awaitUpdate(ReceiverState.STOPPED)
    val left = unfinished.all().single()
    assertEquals("Pixel 7", left.senderName)
    assertEquals(mapOf(0 to "saved:0"), left.complete)
    assertEquals(1_000L + downloads.parts.values.single().size(), left.receivedBytes)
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
    ask(port, id = "test")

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

    assertEquals(listOf("saved:0"), receiver.receive().map { it.uri })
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
      val answer = Wire.readMessage(DataInputStream(it.getInputStream()), Wire.MAX_LIST_BYTES)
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
    patienceMs: Long = 0,
    onProgress: (Progress) -> Unit = {},
    onWrite: (name: String, bytes: Int) -> Unit = { _, _ -> },
  ): IncomingTransfer {
    downloads.onWrite = onWrite
    return IncomingTransfer(
      connect = { connect(port, seenCertificate) },
      codeKey = code,
      deviceName = "Galaxy A52",
      downloads = downloads,
      unfinished = unfinished,
      patienceMs = patienceMs,
      onProgress = onProgress,
    ).also { open += it }
  }

  private var connectionLimit = Int.MAX_VALUE

  private fun connect(port: Int, seenCertificate: ByteArray = certificate): Connection {
    if (connectionLimit-- <= 0) throw IOException("No route")
    val socket = Socket(InetAddress.getLoopbackAddress(), port)
    connection = socket
    open += socket
    return Connection(socket, seenCertificate)
  }

  /** Asks for the files like a real phone, and returns what the sender says from then on. */
  private fun ask(port: Int, id: String): InputStream {
    val socket = connect(port).socket
    val output = DataOutputStream(socket.getOutputStream())
    val handshake = Handshake(Handshake.Role.RECEIVER, codeKey, certificate)
    Wire.writeMessage(output, hello().put("share", Wire.toHex(handshake.share)))
    val answer = Wire.readMessage(DataInputStream(socket.getInputStream()), Wire.MAX_UNPROVEN_BYTES)
    val proof = handshake.proofs(Wire.fromHex(answer.getString("share"))).receiver
    val request = JSONObject().put("proof", Wire.toHex(proof)).put("id", id).put("want", Wire.WANT_FILES)
    Wire.writeMessage(output, request)
    return socket.getInputStream()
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

  /** The location of a part is "part:3", and that of a complete file "saved:3". */
  private class FakeDownloads : Downloads {
    val saved = mutableMapOf<String, ByteArray>()
    val parts = mutableMapOf<String, ByteArrayOutputStream>()
    val discarded = mutableListOf<String>()
    private val uris = mutableMapOf<String, String>()
    private var count = 0
    var onWrite: (name: String, bytes: Int) -> Unit = { _, _ -> }

    override fun create(name: String): FileSink = Sink("part:${count++}", name, ByteArrayOutputStream())

    override fun reopen(location: String, name: String, bytes: Long): FileSink {
      val old = parts[location] ?: throw IOException("$location is gone")
      return Sink(location, name, ByteArrayOutputStream().apply { write(old.toByteArray(), 0, bytes.toInt()) })
    }

    override fun read(location: String): InputStream = ByteArrayInputStream(at(location) ?: throw IOException("Gone"))

    override fun size(location: String) = at(location)?.size?.toLong()

    override fun deleteUnfinished(except: Set<String>) {
      parts.keys.retainAll(except)
    }

    private fun at(location: String) = parts[location]?.toByteArray() ?: uris[location]?.let(saved::get)

    private inner class Sink(
      override val location: String,
      private val name: String,
      private val content: ByteArrayOutputStream,
    ) : FileSink {
      init {
        parts[location] = content
      }

      override fun write(bytes: ByteArray, count: Int) {
        content.write(bytes, 0, count)
        onWrite(name, content.size())
      }

      override fun finish(): String {
        parts -= location
        saved[name] = content.toByteArray()
        return "saved:${uris.size}".also { uris[it] = name }
      }

      override fun pause() {}

      override fun discard() {
        parts -= location
        discarded += name
      }
    }
  }

  private companion object {
    const val TOKEN = 12_345_678
    const val CODE_LIFETIME_MS = 600_000L

    /** Ready to use. Some senders in these tests give up before a busy computer has stretched a key. */
    val codeKey = CodeKey(TOKEN).apply { prepare() }
  }
}
