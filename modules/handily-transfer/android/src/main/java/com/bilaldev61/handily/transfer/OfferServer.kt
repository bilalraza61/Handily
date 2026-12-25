package com.bilaldev61.handily.transfer

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A file on this phone. [open] runs once for every receiver, on a background thread. */
internal class OfferedFile(val name: String, val size: Long?, val open: () -> InputStream)

internal enum class ReceiverState { LOOKING, RECEIVING, DONE, STOPPED }

/** How far one receiver has got. The same receiver keeps its [id] when it reconnects. */
internal data class ReceiverUpdate(
  val id: String,
  val name: String,
  val state: ReceiverState,
  val sentBytes: Long,
  val sentFiles: Int,
)

/**
 * Hands [files] to every phone that knows the code. Several phones can receive at once.
 *
 * The code expires after [codeLifetimeMs] on [clock], which has to go on while the phone sleeps. Phones that used it
 * in time may still finish, even if their connection drops. After [MAX_WRONG_CODES] it stops working at once, also
 * for them. [onCodeExpired] hears about both, and whether phones that used the code may still finish.
 *
 * [certificate] has to be the one [serverSocket] presents, because the proofs are tied to it.
 */
internal class OfferServer(
  private val serverSocket: ServerSocket,
  private val certificate: ByteArray,
  private val codeKey: CodeKey,
  private val deviceName: String,
  private val files: List<OfferedFile>,
  private val stallTimeoutMs: Long = 20_000,
  private val codeLifetimeMs: Long = 10 * 60_000,
  private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
  private val onCodeExpired: (mayFinish: Boolean) -> Unit = {},
  private val onUpdate: (ReceiverUpdate) -> Unit,
) : Closeable {
  private val sessions = ConcurrentHashMap.newKeySet<Session>()
  private val workers = ThreadPoolExecutor(0, MAX_SESSIONS, 10, TimeUnit.SECONDS, SynchronousQueue())
  private val watchdog = Executors.newSingleThreadScheduledExecutor()

  private val startedAt = clock()
  private val hasExpired get() = clock() - startedAt >= codeLifetimeMs

  /** The ids of phones that have proven that they know the code. */
  private val knownReceivers = mutableSetOf<String>()
  private var wrongCodes = 0

  /** What [onCodeExpired] heard last. Null while the code works. */
  private var reportedMayFinish: Boolean? = null

  @Volatile
  var closed = false
    private set

  fun start() {
    val interval = minOf(stallTimeoutMs, codeLifetimeMs) / 4
    watchdog.scheduleWithFixedDelay(
      {
        dropStalledSessions()
        if (hasExpired) expire()
      },
      interval, interval, TimeUnit.MILLISECONDS,
    )
    thread(name = "handily-accept") { acceptReceivers() }
  }

  override fun close() {
    closed = true
    watchdog.shutdownNow()
    serverSocket.closeQuietly()
    sessions.forEach { it.socket.closeQuietly() }
    workers.shutdown()
  }

  private fun acceptReceivers() {
    while (!closed) {
      val socket = try {
        serverSocket.accept()
      } catch (e: IOException) {
        if (closed) return
        Thread.sleep(100)
        continue
      }
      try {
        workers.execute { Session(socket).run() }
      } catch (e: RejectedExecutionException) {
        socket.closeQuietly()
      }
    }
  }

  /**
   * A write to a phone that has left the Wi-Fi can block for many minutes, and sockets have no write timeout.
   * This also gets rid of connections that never say hello.
   */
  private fun dropStalledSessions() {
    val now = System.nanoTime()
    sessions.filter { now - it.deadline > 0 }.forEach { it.socket.closeQuietly() }
  }

  /** Decides whether a phone may see the files. Wrong codes count, so that nobody can try many of them. */
  @Synchronized
  private fun admit(id: String, knowsCode: Boolean): Boolean {
    if (wrongCodes >= MAX_WRONG_CODES) return false
    if (!knowsCode) {
      wrongCodes++
      if (wrongCodes >= MAX_WRONG_CODES) watchdog.execute(::expire)
      return false
    }
    if (hasExpired && id !in knownReceivers) return false
    knownReceivers += id
    return true
  }

  /** Runs on the watchdog. */
  private fun expire() {
    val isUnused: Boolean
    val mayFinish: Boolean
    synchronized(this) {
      isUnused = knownReceivers.isEmpty()
      mayFinish = !isUnused && wrongCodes < MAX_WRONG_CODES
      if (mayFinish == reportedMayFinish) return
      reportedMayFinish = mayFinish
    }
    if (closed) return
    if (isUnused) close()
    onCodeExpired(mayFinish)
  }

  private inner class Session(val socket: Socket) {
    /** When to give up on this connection, on the clock of [System.nanoTime]. Every bit of progress moves it. */
    @Volatile
    var deadline = after(stallTimeoutMs)
      private set

    private var receiver: ReceiverUpdate? = null

    fun run() {
      sessions += this
      try {
        if (closed || !socket.inetAddress.isLocal) return
        socket.tcpNoDelay = true
        serve(
          DataInputStream(BufferedInputStream(socket.getInputStream())),
          DataOutputStream(BufferedOutputStream(socket.getOutputStream())),
        )
      } catch (e: Exception) {
        // Mostly lost connections. Whatever it is, one receiver must not take the app down with it.
        receiver?.let { if (it.state == ReceiverState.RECEIVING) report(it.copy(state = ReceiverState.STOPPED)) }
      } finally {
        sessions -= this
        socket.closeQuietly()
      }
    }

    private fun serve(input: DataInputStream, output: DataOutputStream) {
      val hello = Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES)
      if (hello.optInt("v") != Wire.VERSION) return refuse(output, Failure.DIFFERENT_VERSION)
      val handshake = Handshake(Handshake.Role.SENDER, codeKey, certificate)
      val proofs = handshake.proofs(Wire.fromHex(hello.optString("share")))
      Wire.writeMessage(output, JSONObject().put("ok", true).put("share", Wire.toHex(handshake.share)))

      val request = Wire.readMessage(input, Wire.MAX_UNPROVEN_BYTES)
      val id = request.optString("id").take(MAX_ID_LENGTH)
      val knowsCode = MessageDigest.isEqual(Wire.fromHex(request.optString("proof")), proofs.receiver)
      if (!admit(id, knowsCode)) return refuse(output, Failure.WRONG_CODE)

      val firstFile = request.optInt("file").coerceIn(0, files.size)
      val offset = request.optLong("offset").coerceAtLeast(0)
      val receiver = ReceiverUpdate(
        id = id,
        name = displayName(request.optString("name")),
        state = ReceiverState.LOOKING,
        sentBytes = files.take(firstFile).sumOf { it.size ?: 0L } + offset,
        sentFiles = firstFile,
      )

      Wire.writeMessage(output, welcome(proofs.sender))
      if (request.optString("want") != Wire.WANT_FILES) return report(receiver)

      report(receiver.copy(state = ReceiverState.RECEIVING))
      sendFiles(output, firstFile, offset)
      // The last megabytes may still be in the buffers of both phones, and on a slow Wi-Fi they need a while.
      deadline = after(stallTimeoutMs * 3)
      if (input.readInt() != Wire.RECEIVED) throw EOFException()
      report(this.receiver!!.copy(state = ReceiverState.DONE))
    }

    private fun welcome(proof: ByteArray) = JSONObject()
      .put("ok", true)
      .put("name", deviceName)
      .put("proof", Wire.toHex(proof))
      .put(
        "files",
        JSONArray(files.map { JSONObject().put("name", it.name).put("size", it.size ?: JSONObject.NULL) }),
      )

    private fun refuse(output: DataOutputStream, reason: Failure) =
      Wire.writeMessage(output, JSONObject().put("ok", false).put("error", reason.code))

    private fun sendFiles(output: DataOutputStream, firstFile: Int, firstOffset: Long) {
      val buffer = ByteArray(Int.SIZE_BYTES + Wire.CHUNK_BYTES)
      for (index in firstFile until files.size) {
        val file = files[index]
        val offset = if (index == firstFile) firstOffset else 0
        val startOfFile = receiver!!.sentBytes - offset

        val source = try {
          file.open().also { it.skipFully(offset) }
        } catch (e: Exception) {
          null // Deleted, or this app may no longer read it.
        }
        val end = source?.use { sendChunks(output, it, buffer) } ?: Wire.UNREADABLE
        output.writeInt(end)

        val sent = receiver!!
        report(sent.copy(sentBytes = file.size?.let { startOfFile + it } ?: sent.sentBytes, sentFiles = index + 1))
      }
      output.flush()
    }

    /** Returns the marker that closes this file. Trouble reading it must not break off the whole transfer. */
    private fun sendChunks(output: DataOutputStream, source: InputStream, buffer: ByteArray): Int {
      while (true) {
        val count = try {
          source.read(buffer, Int.SIZE_BYTES, Wire.CHUNK_BYTES)
        } catch (e: IOException) {
          return Wire.UNREADABLE
        }
        if (count < 0) return Wire.END_OF_FILE
        if (count == 0) continue
        ByteBuffer.wrap(buffer).putInt(count)
        output.write(buffer, 0, Int.SIZE_BYTES + count)
        val receiver = receiver!!
        report(receiver.copy(sentBytes = receiver.sentBytes + count))
      }
    }

    private fun report(update: ReceiverUpdate) {
      receiver = update
      deadline = after(stallTimeoutMs)
      onUpdate(update)
    }

    private fun after(milliseconds: Long) = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds)
  }

  internal companion object {
    private const val MAX_SESSIONS = 8

    /** Out of 67 million codes, so guessing right has a chance of 1 in 13 million. */
    const val MAX_WRONG_CODES = 5
    private const val MAX_ID_LENGTH = 40
  }
}

private fun InputStream.skipFully(count: Long) {
  var left = count
  while (left > 0) {
    val skipped = skip(left)
    if (skipped > 0) left -= skipped
    else if (read() >= 0) left--
    else throw EOFException()
  }
}

internal fun Closeable.closeQuietly() {
  try {
    close()
  } catch (_: IOException) {
  }
}
