package com.bilaldev61.handily.transfer

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An open connection to a sender, and the certificate it presented. */
internal class Connection(val socket: Socket, val certificate: ByteArray)

/** The other phone is there, but nothing is on offer any more. */
internal class NobodyThereException(cause: Throwable) : IOException(cause)

internal data class IncomingFile(val name: String, val size: Long?)

/** What became of one file. [uri] is null when the sender could not read it. */
internal data class ReceivedFile(val name: String, val size: Long, val uri: String?)

/** [isConnected] is false while a transfer that lost its connection waits for the sender to come back. */
internal data class Progress(val bytes: Long, val files: Int, val isConnected: Boolean)

/**
 * The receiving side: look at what is on offer with [open], then fetch it with [receive].
 *
 * When the connection drops, [receive] tries again by itself until nothing has arrived for [patienceMs]. Then it
 * throws but keeps what it has, and calling it again carries on from there. After [close], another transfer can still
 * do so, as long as the sender offers the same files.
 */
internal class IncomingTransfer(
  private val connect: () -> Connection,
  private val codeKey: CodeKey,
  private val deviceName: String,
  private val downloads: Downloads,
  private val unfinished: UnfinishedTransfers,
  private val patienceMs: Long = 120_000,
  private val onProgress: (Progress) -> Unit,
) : Closeable {
  private class PartialFile(val sink: FileSink, var bytes: Long)

  private val id = UUID.randomUUID().toString()
  private val received = mutableListOf<ReceivedFile>()
  private var completeBytes = 0L
  private var partial: PartialFile? = null
  private var log: UnfinishedTransfers.Log? = null

  /** What earlier transfers left behind and has not been compared yet, by its position in [files]. */
  @Volatile
  private var kept = emptyMap<Int, KeptFile>()

  /** Whether the sender can compare files. Version 1.1 of the app cannot. */
  private var canCompare = false

  /** Whether [receive] has run before. Then it knows more about the kept files than [keptLocations] does. */
  val hasStarted get() = log != null

  var senderName = ""
    private set
  var files = emptyList<IncomingFile>()
    private set

  @Volatile
  private var socket: Socket? = null
  private val stopSignal = CountDownLatch(1)
  private val isStopped get() = stopSignal.count == 0L

  /** On the clock of [System.nanoTime]. Null as long as nothing has arrived. */
  private var lastProgress: Long? = null

  /** How much of the files is here already, if they turn out to be the same as in an earlier transfer. */
  val keptBytes get() = kept.values.sumOf { it.bytes }

  /** Where the files behind [keptBytes] are. */
  val keptLocations get() = kept.values.map { it.location }.toSet()

  /** How much still has to fit on this phone, as far as the sender knows the sizes. */
  val missingBytes get() = files.sumOf { it.size ?: 0 } - completeBytes - keptBytes - (partial?.bytes ?: 0)

  fun open() {
    exchange(Wire.WANT_LIST) { _, _ -> }
    if (canCompare) kept = unfinished.find(files)
  }

  @Synchronized
  fun receive(): List<ReceivedFile> {
    if (isStopped) throw TransferException(Failure.STOPPED)
    val log = log ?: unfinished.begin(senderName, files, kept).also { log = it }
    while (received.size < files.size) {
      try {
        exchange(Wire.WANT_FILES, ::receiveFiles)
      } catch (e: TransferException) {
        if (!isWorthAnotherTry(e)) throw e
        onProgress(progress(isConnected = false))
        if (stopSignal.await(RETRY_DELAY_MS, TimeUnit.MILLISECONDS)) throw TransferException(Failure.STOPPED)
      }
    }
    log.delete()
    this.log = null
    return received.toList()
  }

  /** Stops a transfer that is running. What has arrived stays, for a later one to go on with. */
  override fun close() {
    stopSignal.countDown()
    socket?.closeQuietly()
    synchronized(this) {
      val isEmpty = kept.isEmpty() && partial.let { it == null || it.bytes == 0L } && received.none { it.uri != null }
      if (isEmpty) {
        discardPartial()
        log?.delete()
      }
      partial?.sink?.pause()
      partial = null
      log = null
    }
  }

  private fun isWorthAnotherTry(e: TransferException): Boolean {
    if (e.failure != Failure.CONNECTION_LOST && e.failure != Failure.UNREACHABLE) return false
    if (e.cause is NobodyThereException) return false
    val last = lastProgress ?: return false
    return System.nanoTime() - last < TimeUnit.MILLISECONDS.toNanos(patienceMs)
  }

  private fun exchange(want: String, body: (DataInputStream, DataOutputStream) -> Unit) {
    val connection = try {
      connect()
    } catch (e: IOException) {
      throw TransferException(if (isStopped) Failure.STOPPED else Failure.UNREACHABLE, e)
    }
    socket = connection.socket
    try {
      if (isStopped) throw TransferException(Failure.STOPPED)
      val input = DataInputStream(BufferedInputStream(connection.socket.getInputStream(), Wire.CHUNK_BYTES))
      val output = DataOutputStream(BufferedOutputStream(connection.socket.getOutputStream()))
      val handshake = Handshake(Handshake.Role.RECEIVER, codeKey, connection.certificate)
      Wire.writeMessage(output, JSONObject().put("v", Wire.VERSION).put("share", Wire.toHex(handshake.share)))
      val answer = readAnswer(input, Wire.MAX_UNPROVEN_BYTES)
      val proofs = handshake.proofs(Wire.fromHex(answer.optString("share")))

      val here = if (want == Wire.WANT_FILES) keptBytesByIndex() else JSONObject()
      Wire.writeMessage(output, request(want, proofs.receiver).put("compare", here.length() > 0))
      readWelcome(input, proofs.sender)
      if (here.length() > 0) Wire.writeMessage(output, here)
      body(input, output)
    } catch (e: IOException) {
      throw when {
        isStopped -> TransferException(Failure.STOPPED, e)
        e is TransferException -> e
        else -> TransferException(Failure.CONNECTION_LOST, e)
      }
    } finally {
      socket = null
      connection.socket.closeQuietly()
    }
  }

  private fun request(want: String, proof: ByteArray) = JSONObject()
    .put("proof", Wire.toHex(proof))
    .put("id", id)
    .put("name", deviceName)
    .put("want", want)
    .put("file", received.size)
    .put("offset", partial?.bytes ?: 0L)

  private fun keptBytesByIndex() = JSONObject().apply { kept.forEach { (index, file) -> put("$index", file.bytes) } }

  private fun readAnswer(input: DataInputStream, maxBytes: Int): JSONObject {
    val answer = Wire.readMessage(input, maxBytes)
    if (answer.optBoolean("ok")) return answer
    val refusal = Failure.entries.find { it.code == answer.optString("error") }
    throw TransferException(refusal ?: Failure.CONNECTION_LOST)
  }

  private fun readWelcome(input: DataInputStream, proof: ByteArray) {
    val welcome = readAnswer(input, Wire.MAX_LIST_BYTES)
    if (!MessageDigest.isEqual(Wire.fromHex(welcome.optString("proof")), proof)) {
      throw TransferException(Failure.WRONG_CODE)
    }
    if (files.isNotEmpty()) return // Reconnected. The offer behind a code never changes.

    senderName = displayName(welcome.optString("name"))
    canCompare = welcome.optBoolean("compares")
    val list = welcome.optJSONArray("files") ?: throw IOException("The welcome lists no files")
    files = List(list.length()) { index ->
      val file = list.optJSONObject(index) ?: throw IOException("Malformed file entry")
      IncomingFile(safeFileName(file.optString("name")), file.optLong("size", -1).takeIf { it >= 0 })
    }
  }

  private fun receiveFiles(input: DataInputStream, output: DataOutputStream) {
    val buffer = ByteArray(Wire.CHUNK_BYTES)
    while (received.size < files.size) receiveFile(input, output, buffer)
    try {
      output.writeInt(Wire.RECEIVED)
      output.flush()
    } catch (_: IOException) {
      // Every file is here, whether the sender hears about it or not.
    }
  }

  private fun receiveFile(input: DataInputStream, output: DataOutputStream, buffer: ByteArray) {
    val index = received.size
    val file = files[index]
    kept[index]?.let { if (reuse(it, input, output, buffer)) return }

    val partial = partial ?: PartialFile(saving { downloads.create(file.name) }, 0).also {
      partial = it
      log?.started(index, it.sink.location)
    }
    while (true) {
      when (val count = input.readInt()) {
        Wire.END_OF_FILE -> return complete(ReceivedFile(file.name, partial.bytes, saving { partial.sink.finish() }))
        Wire.UNREADABLE -> {
          discardPartial()
          return complete(ReceivedFile(file.name, 0, null))
        }
        in 1..buffer.size -> {
          input.readFully(buffer, 0, count)
          saving { partial.sink.write(buffer, count) }
          partial.bytes += count
          report(partial.bytes)
        }
        else -> throw IOException("Chunk of $count bytes is out of range")
      }
    }
  }

  /**
   * Compares a file from an earlier transfer with the one on offer, and tells the sender where to go on. Returns true
   * when that leaves nothing to receive.
   */
  private fun reuse(kept: KeptFile, input: DataInputStream, output: DataOutputStream, buffer: ByteArray): Boolean {
    val index = received.size
    val name = files[index].name
    val here = try {
      downloads.read(kept.location)
    } catch (_: IOException) {
      null // It has been deleted in the meantime.
    }
    val comparison = here.use { compare(it, kept.bytes, input, output, buffer) }

    if (comparison == null) {
      // The sender can no longer read its file. If this phone has all of it, that is good enough.
      this.kept -= index
      complete(if (kept.isComplete) ReceivedFile(name, kept.bytes, kept.location) else ReceivedFile(name, 0, null))
      return true
    }
    if (kept.isComplete) {
      // People can see this file, so it never changes. If another one is on offer, that one gets its own name.
      val isSame = comparison.sameBytes == kept.bytes && comparison.isWholeFile
      answer(output, if (isSame) kept.bytes else 0)
      this.kept -= index
      if (!isSame) return false
      input.readInt() // Nothing is left of this file, so only its end follows.
      complete(ReceivedFile(name, kept.bytes, kept.location))
      return true
    }

    val sink = try {
      downloads.reopen(kept.location, name, comparison.sameBytes)
    } catch (_: IOException) {
      null
    }
    answer(output, if (sink == null) 0 else comparison.sameBytes)
    this.kept -= index
    if (sink != null) partial = PartialFile(sink, comparison.sameBytes)
    return false
  }

  private fun answer(output: DataOutputStream, startAt: Long) {
    output.writeLong(startAt)
    output.flush()
  }

  /** How much of a file is the same from its beginning, and whether the one on offer ends there. */
  private class Comparison(val sameBytes: Long, val isWholeFile: Boolean)

  /** Returns null if the sender cannot read its file. */
  private fun compare(
    here: InputStream?,
    size: Long,
    input: DataInputStream,
    output: DataOutputStream,
    buffer: ByteArray,
  ): Comparison? {
    val theirs = ByteArray(Wire.CHECKSUM_BYTES)
    var sameBytes = 0L
    while (true) {
      // The sender is busy with the same block right now, so this does not wait for its checksum.
      val block = here?.checksum(minOf(size - sameBytes, Wire.COMPARED_BYTES), buffer)
      when (val marker = input.readInt()) {
        Wire.CHECKSUM -> {
          input.readFully(theirs)
          val isSame = block != null && MessageDigest.isEqual(block.checksum, theirs)
          if (isSame) sameBytes += block.bytes
          output.writeBoolean(isSame)
          output.flush()
          report(sameBytes)
        }
        Wire.END_OF_FILE -> return Comparison(sameBytes, isWholeFile = true)
        Wire.MORE_OF_FILE -> return Comparison(sameBytes, isWholeFile = false)
        Wire.UNREADABLE -> return null
        else -> throw IOException("$marker does not belong into a comparison")
      }
    }
  }

  /**
   * Tells trouble with this phone's storage apart from trouble with the connection. A failed write may have
   * saved part of a chunk, so the file cannot be continued and has to start over.
   */
  private fun <T> saving(action: () -> T): T =
    try {
      action()
    } catch (e: IOException) {
      discardPartial()
      throw TransferException(Failure.CANNOT_SAVE, e)
    }

  private fun discardPartial() {
    partial?.sink?.discard()
    partial = null
  }

  private fun complete(result: ReceivedFile) {
    val index = received.size
    received += result
    completeBytes += files[index].size ?: result.size
    partial = null
    if (result.uri == null) log?.gone(index) else log?.completed(index, result.uri)
    report(0)
  }

  /** [bytes] is how much of the current file is here. */
  private fun report(bytes: Long) {
    lastProgress = System.nanoTime()
    onProgress(Progress(completeBytes + bytes, received.size, isConnected = true))
  }

  private fun progress(isConnected: Boolean) =
    Progress(completeBytes + (partial?.bytes ?: 0L), received.size, isConnected)

  private companion object {
    const val RETRY_DELAY_MS = 2_000L
  }
}
