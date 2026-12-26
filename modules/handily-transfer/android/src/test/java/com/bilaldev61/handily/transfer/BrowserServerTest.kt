package com.bilaldev61.handily.transfer

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** Talks to the server like a browser does, over real connections. */
class BrowserServerTest {
  private val folder = createTempDirectory().toFile()
  private val updates = LinkedBlockingQueue<VisitorUpdate>()
  private val moved = LinkedBlockingQueue<MovedFile>()
  private val expiries = LinkedBlockingQueue<Unit>()
  private val content = Random(1).nextBytes(300_000)
  private val photo = OfferedFile("Strand – ä.jpg", content.size.toLong()) { content.inputStream() }
  private var free = 1_000_000_000L
  private var server: BrowserServer? = null
  private var port = 0

  @Volatile
  private var now = 0L

  @After
  fun closeEverything() {
    server?.close()
    folder.deleteRecursively()
  }

  @Test
  fun `serves the page and nothing else to strangers`() {
    val server = start(photo)
    val page = get("/")
    assertEquals(200, page.status)
    assertTrue(page.headers["content-security-policy"]!!.startsWith("default-src 'none'"))
    assertFalse("The page gives a secret away", server.key in page.text || server.code in page.text)
    assertEquals(200, get("/page.js").status)
    assertEquals(200, get("/page.css").status)

    assertEquals(403, get("/api/state").status)
    assertEquals(403, get("/files/none/0").status)
    assertEquals(403, get("/files/none/all").status)
    assertEquals(403, upload("none", "a.txt", ByteArray(3)).status)
    assertEquals(404, get("/../../etc/hosts").status)
    assertEquals(404, get("/fonts/..").status)
    assertTrue(updates.isEmpty())
  }

  @Test
  fun `waits until somebody allows the device`() {
    val server = start(photo)
    val token = join("key" to server.key)!!
    val visitor = updates.next()
    assertEquals(VisitorState.ASKING, visitor.state)
    assertEquals("iPhone", visitor.name)

    val asking = state(token)
    assertEquals("asking", asking.getString("state"))
    assertEquals(visitor.number, asking.getInt("number"))
    assertFalse(asking.has("files"))
    assertEquals(403, get("/files/$token/0").status)
    assertEquals(403, upload(token, "a.txt", ByteArray(3)).status)

    server.answer(visitor.id, true)
    val allowed = state(token)
    assertEquals("Strand – ä.jpg", allowed.getJSONArray("files").getJSONObject(0).getString("name"))
    assertEquals(200, get("/files/$token/0").status)

    server.answer(visitor.id, false)
    assertEquals("refused", state(token).getString("state"))
    assertEquals(403, get("/files/$token/0").status)
  }

  @Test
  fun `delivers a file unchanged, also the rest of it`() {
    val token = connect(start(photo))
    val whole = get("/files/$token/0")
    assertArrayEquals(content, whole.body)
    assertEquals("${content.size}", whole.headers["content-length"])
    assertTrue(whole.headers["content-disposition"]!!.endsWith("filename*=UTF-8''Strand%20%E2%80%93%20%C3%A4.jpg"))
    assertEquals("Strand – ä.jpg", moved.next().name)

    val tag = whole.headers["etag"]!!
    val rest = get("/files/$token/0", "Range" to "bytes=100000-", "If-Range" to tag)
    assertEquals(206, rest.status)
    assertEquals("bytes 100000-299999/300000", rest.headers["content-range"])
    assertArrayEquals(content.copyOfRange(100_000, content.size), rest.body)

    assertEquals(200, get("/files/$token/0", "Range" to "bytes=5-", "If-Range" to "\"old\"").status)
    assertEquals(416, get("/files/$token/0", "Range" to "bytes=300000-").status)
    assertEquals(404, get("/files/$token/7").status)
    assertEquals(404, get("/files/$token/-1").status)
  }

  @Test
  fun `delivers files of unknown size, and does not hide missing parts`() {
    val token = connect(
      start(
        OfferedFile("a", null) { content.inputStream() },
        OfferedFile("b", 400_000) { content.inputStream() },
        OfferedFile("c", 5) { throw IOException("Gone") },
      ),
    )
    assertArrayEquals(content, get("/files/$token/0").body)
    assertEquals("a", moved.next().name)
    val short = get("/files/$token/1")
    assertTrue(short.body.size < short.headers["content-length"]!!.toInt())
    assertEquals(410, get("/files/$token/2").status)
    assertNull(moved.poll(200, TimeUnit.MILLISECONDS))
  }

  @Test
  fun `packs all files into one archive`() {
    val token = connect(start(photo, photo, OfferedFile("empty", 0) { ByteArray(0).inputStream() }))
    assertTrue(state(token).getBoolean("hasArchive"))
    val archive = ZipInputStream(get("/files/$token/all").body.inputStream())
    val files = generateSequence { archive.nextEntry }.map { it.name to archive.readBytes() }.toList()
    assertEquals(listOf("Strand – ä.jpg", "Strand – ä (2).jpg", "empty"), files.map { it.first })
    assertArrayEquals(content, files[1].second)
    assertEquals(3, List(3) { moved.next() }.size)
  }

  @Test
  fun `saves what a browser sends`() {
    val token = connect(start())
    assertEquals(200, upload(token, "../../Fotos/a+b ü.jpg", content).status)
    val file = moved.next()
    assertEquals("a+b ü.jpg", file.name)
    assertEquals("saved:a+b ü.jpg", file.uri)
    assertArrayEquals(content, File(folder, "a+b ü.jpg").readBytes())

    assertEquals(200, upload(token, "empty.txt", ByteArray(0)).status)
    assertEquals(0L, File(folder, "empty.txt").length())
  }

  @Test
  fun `keeps nothing of an upload that breaks off or does not fit`() {
    val token = connect(start())
    Socket(InetAddress.getLoopbackAddress(), port).use {
      it.getOutputStream().write(
        "POST /api/upload?name=half.bin HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Handily-Token: $token\r\nContent-Length: 1000\r\n\r\nabc"
          .toByteArray(),
      )
      updates.first { update -> update.movement?.bytes == 3L }
    }
    updates.first { it.movement == null }
    free = 10
    assertEquals(507, upload(token, "big.bin", ByteArray(11)).status)
    assertEquals(emptyList<String>(), folder.list()!!.toList())
    assertTrue(moved.isEmpty())
  }

  @Test
  fun `does not take files unless it may`() {
    val token = connect(start(photo, canReceive = false))
    assertTrue(state(token).isNull("freeBytes"))
    assertEquals(404, upload(token, "a.txt", ByteArray(3)).status)
  }

  @Test
  fun `accepts the typed code, but only a few wrong ones`() {
    val server = start(photo)
    val early = join("code" to "${server.code.take(3)} ${server.code.drop(3)}")!!
    server.answer(updates.next().id, true)

    val wrong = if (server.code == "000000") "111111" else "000000"
    repeat(BrowserServer.MAX_WRONG_CODES) { assertNull(join("code" to wrong)) }
    expiries.next()
    assertNull(join("code" to server.code))
    assertNull(join("key" to server.key))
    assertEquals(200, get("/files/$early/0").status)
  }

  @Test
  fun `lets nobody join after ten minutes`() {
    val server = start(photo, joinLifetimeMs = 200)
    now = 200
    expiries.next()
    assertNull(join("key" to server.key))
  }

  @Test
  fun `turns away websites and odd requests`() {
    start(photo)
    assertEquals(403, get("/", "Host" to "evil.example").status)
    assertEquals(403, get("/", "Host" to "8.8.8.8:$port").status)
    assertEquals(400, send("nonsense\r\n\r\n".toByteArray()).status)
    assertEquals(400, send("GET /${"a".repeat(20_000)} HTTP/1.1\r\n\r\n".toByteArray()).status)
    assertEquals(413, request("POST", "/api/join", ByteArray(5_000)).status)
    assertEquals(400, request("POST", "/api/join", "{".toByteArray()).status)
    assertEquals(200, get("/").status)
  }

  @Test
  fun `names devices`() {
    val mac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Version/18.0 Safari/605.1.15"
    assertEquals("Mac", BrowserServer.describeBrowser(mac, false))
    assertEquals("iPad", BrowserServer.describeBrowser(mac, true))
    assertEquals("Windows PC", BrowserServer.describeBrowser("Mozilla/5.0 (Windows NT 10.0)", true))
    assertEquals("Another device", BrowserServer.describeBrowser("", false))
    assertEquals("attachment; filename=\"a_b_.txt\"; filename*=UTF-8''a%22b%0A.txt", BrowserServer.attachment("a\"b\n.txt"))
  }

  private fun start(vararg files: OfferedFile, canReceive: Boolean = true, joinLifetimeMs: Long = 600_000): BrowserServer {
    val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    port = socket.localPort
    val downloads = FolderDownloads(
      folder,
      publish = { "saved:${it.name}" },
      find = { File(folder, it.removePrefix("saved:")) },
      rename = ::replace,
    )
    return BrowserServer(
      serverSocket = socket,
      deviceName = "Pixel 7",
      files = files.toList(),
      inbox = if (canReceive) Inbox({ downloads }, { free }) else null,
      joinLifetimeMs = joinLifetimeMs,
      clock = { now },
      onJoinExpired = { expiries += Unit },
      onFile = { moved += it },
      onUpdate = { updates += it },
    ).also {
      server = it
      it.start()
    }
  }

  private fun connect(server: BrowserServer): String {
    val token = join("key" to server.key)!!
    server.answer(updates.next().id, true)
    updates.next()
    return token
  }

  private fun join(secret: Pair<String, String>): String? {
    val answer = request("POST", "/api/join", JSONObject().put(secret.first, secret.second).toString().toByteArray())
    return if (answer.status == 200) JSONObject(answer.text).getString("token") else null
  }

  private fun state(token: String) = JSONObject(get("/api/state", "X-Handily-Token" to token).text)

  private fun upload(token: String, name: String, bytes: ByteArray) = request(
    "POST",
    "/api/upload?name=${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}",
    bytes,
    "X-Handily-Token" to token,
  )

  private fun get(path: String, vararg headers: Pair<String, String>) = request("GET", path, ByteArray(0), *headers)

  private fun request(method: String, path: String, body: ByteArray, vararg headers: Pair<String, String>): Answer {
    val all = mapOf("Host" to "127.0.0.1:$port", "User-Agent" to "Mozilla/5.0 (iPhone)", "Content-Length" to "${body.size}") + headers
    val head = all.map { (name, value) -> "$name: $value\r\n" }.joinToString("")
    return send("$method $path HTTP/1.1\r\n$head\r\n".toByteArray() + body)
  }

  private fun send(bytes: ByteArray): Answer = Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
    socket.soTimeout = 10_000
    try {
      socket.getOutputStream().write(bytes)
    } catch (_: IOException) {
      // The answer may come before everything is sent.
    }
    Answer(socket.getInputStream().readBytes())
  }

  private class Answer(raw: ByteArray) {
    private val split = String(raw, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
    private val lines = String(raw, 0, split, Charsets.ISO_8859_1).split("\r\n")
    val status = lines[0].split(' ')[1].toInt()
    val headers = lines.drop(1).associate { it.substringBefore(": ").lowercase() to it.substringAfter(": ") }
    val body = raw.copyOfRange(split + 4, raw.size).let { if (headers["transfer-encoding"] == "chunked") join(it) else it }
    val text get() = String(body)

    private fun join(chunks: ByteArray): ByteArray {
      val input: InputStream = chunks.inputStream()
      val whole = ByteArrayOutputStream()
      while (true) {
        val line = generateSequence { input.read().toChar() }.takeWhile { it != '\n' }.joinToString("").trim()
        val chunk = ByteArray(line.toInt(16)).also { input.read(it) }
        repeat(2) { input.read() }
        if (chunk.isEmpty()) return whole.toByteArray()
        whole.write(chunk)
      }
    }
  }

  private fun <T> LinkedBlockingQueue<T>.next(): T = poll(10, TimeUnit.SECONDS) ?: throw AssertionError("Nothing came")

  private fun <T> LinkedBlockingQueue<T>.first(isWanted: (T) -> Boolean): T {
    while (true) next().let { if (isWanted(it)) return it }
  }
}
