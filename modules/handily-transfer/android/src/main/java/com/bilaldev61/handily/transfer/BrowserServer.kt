package com.bilaldev61.handily.transfer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

internal enum class VisitorState { ASKING, ALLOWED, REFUSED }

/** A file on its way to or from a browser. */
internal class Movement(val isSending: Boolean, val name: String, val bytes: Long, val size: Long?)

/** [number] is on both screens, so that people can tell which device is asking. */
internal data class VisitorUpdate(
  val id: String,
  val name: String,
  val number: Int,
  val state: VisitorState,
  val movement: Movement?,
)

/** A file that went to or came from a browser as a whole. [uri] is null for the ones this phone sent. */
internal class MovedFile(val visitor: VisitorUpdate, val name: String, val size: Long?, val uri: String?)

/** Where the browser puts what it sends. */
internal class Inbox(val downloads: () -> Downloads, val freeBytes: () -> Long)

/**
 * Serves a page to browsers on the same network, for devices that do not have this app. The page downloads [files]
 * and, if there is an [inbox], sends files to this phone.
 *
 * Browsers warn about every certificate that no authority has signed, so this has to be plain HTTP: anyone who can
 * listen in on the network can read what is transferred. What it does protect against is somebody who only finds the
 * server. They need [key], which is in the QR code, or [code], which people type, and then somebody has to [answer]
 * for them on this phone. Everything else takes the token that the browser got when it joined, and only works from
 * the address it joined from.
 *
 * Nobody can join any more after [joinLifetimeMs] or [MAX_WRONG_CODES]. [onJoinExpired] hears about it. Devices that
 * have joined may go on.
 */
internal class BrowserServer(
  private val serverSocket: ServerSocket,
  private val deviceName: String,
  private val files: List<OfferedFile>,
  private val inbox: Inbox?,
  private val fonts: (name: String) -> InputStream? = { null },
  private val stallTimeoutMs: Long = 120_000,
  private val joinLifetimeMs: Long = 10 * 60_000,
  private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
  private val onJoinExpired: () -> Unit = {},
  private val onFile: (MovedFile) -> Unit = {},
  private val onUpdate: (VisitorUpdate) -> Unit,
) : Closeable {
  private val random = SecureRandom()

  /** Too long to guess, so wrong ones need no counting. */
  val key = secret()
  val code = "%06d".format(null, random.nextInt(1_000_000))

  private val exchanges = ConcurrentHashMap.newKeySet<Exchange>()
  private val workers = ThreadPoolExecutor(0, MAX_EXCHANGES, 10, TimeUnit.SECONDS, SynchronousQueue())
  private val watchdog = Executors.newSingleThreadScheduledExecutor()
  private val visitors = ConcurrentHashMap<String, Visitor>()
  private val startedAt = clock()
  private var wrongCodes = 0
  private var hasReported = false
  private val mayJoin get() = wrongCodes < MAX_WRONG_CODES && clock() - startedAt < joinLifetimeMs

  /** Browsers go on with a download only if this is still the same. */
  private val version = secret().take(12)

  /** All of them in one archive. Up to 4 GB, every program can open those. */
  private val archiveBytes =
    if (files.size > 1 && files.all { it.size != null }) files.sumOf { it.size!! }.takeIf { it < MAX_ARCHIVE_BYTES } else null

  @Volatile
  private var closed = false

  fun start() {
    val interval = minOf(stallTimeoutMs, joinLifetimeMs) / 4
    watchdog.scheduleWithFixedDelay(::checkTime, interval, interval, TimeUnit.MILLISECONDS)
    thread(name = "handily-browser") { acceptBrowsers() }
  }

  /** Decides about a device that is asking to connect. */
  fun answer(id: String, isAllowed: Boolean) {
    val visitor = visitors.values.find { it.id == id } ?: return
    visitor.decide(if (isAllowed) VisitorState.ALLOWED else VisitorState.REFUSED)
    if (!isAllowed) exchanges.filter { it.visitor === visitor }.forEach { it.socket.closeQuietly() }
  }

  override fun close() {
    closed = true
    watchdog.shutdownNow()
    serverSocket.closeQuietly()
    exchanges.forEach { it.socket.closeQuietly() }
    workers.shutdown()
  }

  private fun acceptBrowsers() {
    while (!closed) {
      val socket = try {
        serverSocket.accept()
      } catch (_: IOException) {
        if (closed) return
        Thread.sleep(100)
        continue
      }
      try {
        workers.execute { Exchange(socket).run() }
      } catch (_: RejectedExecutionException) {
        socket.closeQuietly()
      }
    }
  }

  private fun checkTime() {
    val now = System.nanoTime()
    // A browser that has left the Wi-Fi can block a write for many minutes.
    exchanges.filter { now - it.deadline > 0 }.forEach { it.socket.closeQuietly() }
    val hasJustExpired = synchronized(this) { (!mayJoin && !hasReported).also { if (it) hasReported = true } }
    if (hasJustExpired && !closed) onJoinExpired()
  }

  /** Returns the new visitor's token, or null if they may not join. */
  @Synchronized
  private fun join(request: JSONObject, exchange: Exchange, userAgent: String): String? {
    if (!mayJoin) return null
    val typed = request.optString("code").filter(Char::isDigit)
    if (!isSame(request.optString("key"), key) && !isSame(typed, code)) {
      if (typed.isNotEmpty() && ++wrongCodes >= MAX_WRONG_CODES) watchdog.execute(::checkTime)
      return null
    }
    if (visitors.values.count { it.update.state == VisitorState.ASKING } >= MAX_ASKING) return null

    val token = secret()
    val visitor = Visitor(
      address = exchange.socket.inetAddress.hostAddress.orEmpty(),
      first = VisitorUpdate(
        id = secret().take(12),
        name = describeBrowser(userAgent, request.optBoolean("touch")),
        number = 10 + random.nextInt(90),
        state = VisitorState.ASKING,
        movement = null,
      ),
    )
    visitors[token] = visitor
    onUpdate(visitor.update)
    return token
  }

  private fun secret() = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(null, it) }

  private fun isSame(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

  private inner class Visitor(val address: String, first: VisitorUpdate) {
    val id = first.id

    @Volatile
    var update = first
      private set

    /** Browsers may load several files at once. The one that started last is the one to show. */
    private val movements = LinkedHashMap<Any, Movement>()

    @Synchronized
    fun decide(state: VisitorState) {
      if (update.state == state) return
      update = update.copy(state = state)
      onUpdate(update)
    }

    @Synchronized
    fun move(transfer: Any, movement: Movement?) {
      if (movement == null) movements -= transfer else movements[transfer] = movement
      update = update.copy(movement = movements.values.lastOrNull())
      onUpdate(update)
    }
  }

  private class Request(val method: String, val path: String, val query: String, val headers: Map<String, String>)

  /** One request and its answer. Every connection is only used once, which keeps this simple. */
  private inner class Exchange(val socket: Socket) {
    /** When to give up on this connection, on the clock of [System.nanoTime]. Every bit of progress moves it. */
    @Volatile
    var deadline = after(HEADER_TIMEOUT_MS)
      private set

    @Volatile
    var visitor: Visitor? = null
      private set

    private val input = BufferedInputStream(socket.getInputStream())
    private val output = BufferedOutputStream(socket.getOutputStream(), BUFFER_BYTES)

    fun run() {
      exchanges += this
      try {
        if (closed || !socket.inetAddress.isLocal) return
        socket.soTimeout = stallTimeoutMs.toInt()
        val request = readRequest() ?: return respond(400)
        deadline = after(stallTimeoutMs)
        answer(request)
      } catch (_: Exception) {
        // Mostly people who cancel. Whatever it is, one browser must not take the app down with it.
      } finally {
        exchanges -= this
        visitor?.move(this, null)
        socket.closeQuietly()
      }
    }

    private fun answer(request: Request) {
      // With a name of its own, a website could make the browser treat this server as part of itself.
      val host = request.headers["host"].orEmpty().substringBefore(':')
      if (parseAddress(host)?.isLocal != true) return respond(403)

      val parts = request.path.split('/').drop(1)
      when {
        request.method == "GET" && request.path in PAGE -> sendPage(request.path)
        request.method == "GET" && parts[0] == "fonts" && parts.size == 2 -> sendFont(parts[1])
        request.method == "POST" && request.path == "/api/join" -> join(request)
        request.method == "GET" && request.path == "/api/state" -> sendState(request)
        request.method == "POST" && request.path == "/api/upload" -> receive(request)
        // A download is a plain link. It cannot have headers, so its token has to be in the address.
        request.method == "GET" && parts[0] == "files" && parts.size >= 3 -> {
          if (!admit(request, parts[1])) return respond(403)
          if (parts[2] == "all") return sendArchive()
          val index = parts[2].toIntOrNull() ?: return respond(404)
          sendFile(files.getOrNull(index) ?: return respond(404), index, request)
        }
        else -> respond(404)
      }
    }

    private fun find(token: String?): Visitor? =
      token?.let(visitors::get)?.takeIf { it.address == socket.inetAddress.hostAddress }

    private fun admit(request: Request, token: String? = request.headers[TOKEN_HEADER]): Boolean {
      visitor = find(token)
      return visitor?.update?.state == VisitorState.ALLOWED
    }

    private fun join(request: Request) {
      val length = request.headers["content-length"]?.toIntOrNull() ?: return respond(400)
      if (length !in 0..MAX_JOIN_BYTES) return respond(413)
      val body = ByteArray(length)
      var read = 0
      while (read < length) read += input.read(body, read, length - read).also { if (it < 0) return }
      val json = try {
        JSONObject(String(body))
      } catch (_: JSONException) {
        return respond(400)
      }
      val token = join(json, this, request.headers["user-agent"].orEmpty())
      if (token != null) return respondJson(JSONObject().put("token", token))
      respondJson(JSONObject().put("isOver", synchronized(this@BrowserServer) { !mayJoin }), status = 403)
    }

    private fun sendState(request: Request) {
      val visitor = find(request.headers[TOKEN_HEADER]) ?: return respond(403)
      val state = visitor.update.state
      val json = JSONObject()
        .put("state", state.name.lowercase())
        .put("number", visitor.update.number)
        .put("device", deviceName)
      if (state == VisitorState.ALLOWED) {
        json
          .put("files", JSONArray(files.map { JSONObject().put("name", it.name).put("size", it.size ?: JSONObject.NULL) }))
          .put("hasArchive", archiveBytes != null)
          .put("freeBytes", inbox?.freeBytes?.invoke() ?: JSONObject.NULL)
      }
      respondJson(json)
    }

    private fun sendFile(file: OfferedFile, index: Int, request: Request) {
      // Some apps say 0 when they do not know.
      val size = file.size?.takeIf { it > 0 }
      val tag = "\"$version-$index\""
      val range = request.headers["range"]?.takeIf { request.headers["if-range"].let { it == null || it == tag } }
      val start = if (size == null || range == null) 0L else startOf(range, size)
      if (start == null) return respond(416, "Content-Range" to "bytes */$size")

      val source = try {
        file.open()
      } catch (_: Exception) {
        return respond(410) // Deleted, or this app may no longer read it.
      }
      source.use {
        source.skipFully(start)
        val headers = mutableListOf(
          "Content-Type" to "application/octet-stream",
          "Content-Disposition" to attachment(safeFileName(file.name)),
          "ETag" to tag,
        )
        if (size == null) {
          headers += "Transfer-Encoding" to "chunked"
        } else {
          headers += "Accept-Ranges" to "bytes"
          headers += "Content-Length" to "${size - start}"
          if (start > 0) headers += "Content-Range" to "bytes $start-${size - 1}/$size"
        }
        writeHead(if (start > 0) 206 else 200, headers)

        var sent: Long = start
        fun report() = visitor!!.move(this, Movement(true, file.name, sent, size))
        report()
        val body = if (size == null) ChunkedOutput(output) else output
        copy(source, body, limit = size?.minus(start)) {
          sent += it
          report()
        }
        // Closing the connection early is the only way left to tell the browser that something is missing.
        if (size != null && sent < size) return
        if (body is ChunkedOutput) body.finish()
        if (hasArrived()) onFile(MovedFile(visitor!!.update, file.name, sent, null))
      }
    }

    /** Reads "bytes=100-", which is all that browsers use to go on with a download. Anything else gets the whole file. */
    private fun startOf(range: String, size: Long): Long? {
      val start = Regex("bytes=(\\d{1,18})-").matchEntire(range.trim())?.groupValues?.get(1)?.toLong() ?: return 0
      return start.takeIf { it < size }
    }

    /** Saving files one by one is tedious on an iPhone. It opens archives by itself. */
    private fun sendArchive() {
      if (archiveBytes == null) return respond(404)
      val name = "Handily ${files.size} files.zip"
      writeHead(
        200,
        listOf(
          "Content-Type" to "application/zip",
          "Content-Disposition" to attachment(name),
          "Transfer-Encoding" to "chunked",
        ),
      )
      var sent = 0L
      val body = ChunkedOutput(output)
      val archive = ZipOutputStream(body)
      archive.setLevel(Deflater.NO_COMPRESSION) // Photos and videos do not get any smaller.
      val names = mutableSetOf<String>()
      val complete = mutableListOf<OfferedFile>()
      for (file in files) {
        val source = file.open() // An archive without this file would look complete, so rather break off.
        source.use {
          archive.putNextEntry(ZipEntry(uniqueName(safeFileName(file.name), names)))
          copy(source, archive, limit = null) {
            sent += it
            if (sent > MAX_ARCHIVE_BYTES) throw IOException("Too big for an archive")
            visitor!!.move(this, Movement(true, file.name, sent, archiveBytes))
          }
          archive.closeEntry()
        }
        complete += file
      }
      archive.finish()
      body.finish()
      if (hasArrived()) complete.forEach { onFile(MovedFile(visitor!!.update, it.name, it.size, null)) }
    }

    private fun uniqueName(name: String, taken: MutableSet<String>): String {
      val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
      return generateSequence(1) { it + 1 }
        .map { if (it == 1) name else "${name.removeSuffix(extension)} ($it)$extension" }
        .first { taken.add(it.lowercase()) }
    }

    private fun receive(request: Request) {
      if (!admit(request)) return respond(403)
      if (inbox == null) return respond(404)
      val size = request.headers["content-length"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return respond(411)
      if (size > inbox.freeBytes()) return respond(507)
      val name = safeFileName(decodeUrl(request.query.substringAfter("name=", "").substringBefore('&')))
      if (request.headers["expect"] != null) {
        output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
        output.flush()
      }

      val sink = try {
        inbox.downloads().create(name)
      } catch (_: Exception) {
        return respond(507)
      }
      val uri = try {
        val buffer = ByteArray(BUFFER_BYTES)
        var received = 0L
        visitor!!.move(this, Movement(false, name, 0, size))
        while (received < size) {
          val count = input.read(buffer, 0, minOf(buffer.size.toLong(), size - received).toInt())
          if (count < 0) throw IOException("The browser stopped")
          sink.write(buffer, count)
          received += count
          deadline = after(stallTimeoutMs)
          visitor!!.move(this, Movement(false, name, received, size))
        }
        sink.finish()
      } catch (e: Exception) {
        sink.discard()
        // If the browser is still there, the phone could not save the file.
        if (e !is SocketTimeoutException && !closed) respond(507)
        return
      }
      onFile(MovedFile(visitor!!.update, name, size, uri))
      respondJson(JSONObject().put("ok", true))
    }

    private fun sendPage(path: String) {
      val (file, type) = PAGE.getValue(path)
      val content = BrowserServer::class.java.getResourceAsStream("/handily-browser/$file")!!.use { it.readBytes() }
      respond(200, "Content-Type" to "$type; charset=utf-8", body = content)
    }

    private fun sendFont(name: String) {
      val content = fonts(name)?.use { it.readBytes() } ?: return respond(404)
      respond(200, "Content-Type" to "font/ttf", body = content)
    }

    private fun respondJson(json: JSONObject, status: Int = 200) =
      respond(status, "Content-Type" to "application/json", body = json.toString().toByteArray())

    private fun respond(status: Int, vararg headers: Pair<String, String>, body: ByteArray = ByteArray(0)) {
      writeHead(status, headers.toList() + ("Content-Length" to "${body.size}"))
      output.write(body)
      hasArrived()
    }

    private fun writeHead(status: Int, headers: List<Pair<String, String>>) {
      val head = StringBuilder("HTTP/1.1 $status ${REASONS[status] ?: "Error"}\r\n")
      (headers + SAFETY_HEADERS).forEach { (name, value) -> head.append("$name: $value\r\n") }
      output.write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
    }

    /**
     * Ends the answer and waits for the browser to hang up, which it does once it has everything. Closing right away
     * could also throw away what is still on its way.
     */
    private fun hasArrived(): Boolean {
      output.flush()
      socket.shutdownOutput()
      deadline = after(stallTimeoutMs)
      socket.soTimeout = minOf(stallTimeoutMs, LINGER_MS).toInt()
      val rest = ByteArray(BUFFER_BYTES)
      val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(stallTimeoutMs)
      try {
        while (input.read(rest) >= 0 && System.nanoTime() < end) Unit
      } catch (_: SocketTimeoutException) {
        // Some browsers keep the connection for a while. The data has long left this phone.
      } catch (_: IOException) {
        return false
      }
      return true
    }

    private fun copy(source: InputStream, target: OutputStream, limit: Long?, onCopied: (Int) -> Unit) {
      val buffer = ByteArray(BUFFER_BYTES)
      var left = limit ?: Long.MAX_VALUE
      while (left > 0) {
        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (count < 0) return
        target.write(buffer, 0, count)
        left -= count
        deadline = after(stallTimeoutMs)
        onCopied(count)
      }
    }

    private fun readRequest(): Request? {
      val head = StringBuilder()
      while (!head.endsWith("\r\n\r\n")) {
        val byte = input.read()
        if (byte < 0 || head.length >= MAX_HEAD_BYTES) return null
        head.append(byte.toChar())
      }
      val lines = head.trimEnd().split("\r\n")
      val (method, target) = lines[0].split(' ').takeIf { it.size == 3 } ?: return null
      val headers = lines.drop(1).associate {
        it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim()
      }
      return Request(method, target.substringBefore('?'), target.substringAfter('?', ""), headers)
    }

    private fun after(milliseconds: Long) = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds)
  }

  internal companion object {
    const val MAX_WRONG_CODES = 5
    private const val MAX_EXCHANGES = 24
    private const val MAX_ASKING = 5
    private const val MAX_HEAD_BYTES = 16_384
    private const val MAX_JOIN_BYTES = 1_024
    private const val BUFFER_BYTES = 65_536
    private const val HEADER_TIMEOUT_MS = 15_000L
    private const val LINGER_MS = 10_000L
    private const val MAX_ARCHIVE_BYTES = 4_000_000_000L
    private const val TOKEN_HEADER = "x-handily-token"

    private val PAGE = mapOf(
      "/" to ("index.html" to "text/html"),
      "/page.css" to ("page.css" to "text/css"),
      "/page.js" to ("page.js" to "text/javascript"),
    )

    private val SAFETY_HEADERS = listOf(
      "Connection" to "close",
      "Cache-Control" to "no-store",
      "X-Content-Type-Options" to "nosniff",
      "X-Frame-Options" to "DENY",
      "Referrer-Policy" to "no-referrer",
      "Content-Security-Policy" to "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; " +
        "connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    )

    private val REASONS = mapOf(
      200 to "OK", 206 to "Partial Content", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found",
      410 to "Gone", 411 to "Length Required", 413 to "Content Too Large", 416 to "Range Not Satisfiable",
      507 to "Insufficient Storage",
    )

    /** The first name is for old browsers. The second one has every letter. */
    fun attachment(name: String): String {
      val plain = name.map { if (it in ' '..'~' && it !in "\"\\%") it else '_' }.joinToString("")
      return "attachment; filename=\"$plain\"; filename*=UTF-8''${encodeUrl(name)}"
    }

    private fun encodeUrl(text: String) = text.toByteArray().joinToString("") {
      val char = it.toInt().toChar()
      if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") "$char" else "%%%02X".format(null, it)
    }

    /** Browsers do not say what a device is called, only what it is. */
    fun describeBrowser(userAgent: String, hasTouch: Boolean): String = when {
      "iPhone" in userAgent -> "iPhone"
      "iPad" in userAgent -> "iPad"
      "Macintosh" in userAgent -> if (hasTouch) "iPad" else "Mac" // iPads pretend to be a Mac.
      "Android" in userAgent -> "Android device"
      "CrOS" in userAgent -> "Chromebook"
      "Windows" in userAgent -> "Windows PC"
      "Linux" in userAgent -> "Linux PC"
      else -> "Another device"
    }

    fun decodeUrl(text: String): String =
      try {
        java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
      } catch (_: IllegalArgumentException) {
        "file"
      }
  }
}

/** For answers whose length is not known in advance. Without [finish], the browser knows that something is missing. */
private class ChunkedOutput(private val output: OutputStream) : OutputStream() {
  override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

  override fun write(bytes: ByteArray, offset: Int, count: Int) {
    if (count == 0) return
    output.write("${count.toString(16)}\r\n".toByteArray())
    output.write(bytes, offset, count)
    output.write("\r\n".toByteArray())
  }

  override fun flush() = output.flush()

  fun finish() = output.write("0\r\n\r\n".toByteArray())
}
