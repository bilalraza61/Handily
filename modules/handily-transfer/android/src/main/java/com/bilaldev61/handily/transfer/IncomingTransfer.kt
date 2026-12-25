package com.bilaldev61.handily.transfer

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID

/** An open connection to a sender, and the certificate it presented. */
internal class Connection(val socket: Socket, val certificate: ByteArray)

internal data class IncomingFile(val name: String, val size: Long?)

/** What became of one file. [uri] is null when the sender could not read it. */
internal data class ReceivedFile(val name: String, val size: Long, val uri: String?)

/** Where one incoming file is written. Exactly one of [finish] and [discard] ends it. */
internal interface FileSink {
  fun write(bytes: ByteArray, count: Int)

  /** Makes the file visible to other apps and returns its uri. */
  fun finish(): String

  fun discard()
}

/**
 * The receiving side: look at what is on offer with [open], then fetch it with [receive].
 *
 * When the connection drops, [receive] throws but keeps what it has, and calling it again carries on from there.
 */
internal class IncomingTransfer(
  private val connect: () -> Connection,
  private val codeKey: CodeKey,
  private val deviceName: String,
  private val createSink: (name: String) -> FileSink,
  private val onProgress: (receivedBytes: Long, receivedFiles: Int) -> Unit,
) : Closeable {
  private class PartialFile(val sink: FileSink) {
    var bytes = 0L
  }

  private val id = UUID.randomUUID().toString()
  private val received = mutableListOf<ReceivedFile>()
  private var completeBytes = 0L
  private var partial: PartialFile? = null

  var senderName = ""
    private set
  var files = emptyList<IncomingFile>()
    private set

  @Volatile
  private var socket: Socket? = null

  @Volatile
  private var stopped = false

  fun open() = exchange(Wire.WANT_LIST) { _, _ -> }

  @Synchronized
  fun receive(): List<ReceivedFile> {
    exchange(Wire.WANT_FILES) { input, output ->
      val buffer = ByteArray(Wire.CHUNK_BYTES)
      while (received.size < files.size) receiveFile(input, buffer)
      try {
        output.writeInt(Wire.RECEIVED)
        output.flush()
      } catch (_: IOException) {
        // Every file is here, whether the sender hears about it or not.
      }
    }
    return received.toList()
  }

  /** Stops a transfer that is running and throws away the unfinished file. Files that are complete stay. */
  override fun close() {
    stopped = true
    socket?.closeQuietly()
    synchronized(this) { discardPartial() }
  }

  private fun exchange(want: String, body: (DataInputStream, DataOutputStream) -> Unit) {
    val connection = try {
      connect()
    } catch (e: IOException) {
      throw TransferException(if (stopped) Failure.STOPPED else Failure.UNREACHABLE, e)
    }
    socket = connection.socket
    try {
      if (stopped) throw TransferException(Failure.STOPPED)
      val input = DataInputStream(BufferedInputStream(connection.socket.getInputStream(), Wire.CHUNK_BYTES))
      val output = DataOutputStream(BufferedOutputStream(connection.socket.getOutputStream()))
      val handshake = Handshake(Handshake.Role.RECEIVER, codeKey, connection.certificate)
      Wire.writeMessage(output, JSONObject().put("v", Wire.VERSION).put("share", Wire.toHex(handshake.share)))
      val answer = readAnswer(input, Wire.MAX_UNPROVEN_BYTES)
      val proofs = handshake.proofs(Wire.fromHex(answer.optString("share")))
      Wire.writeMessage(output, request(want, proofs.receiver))
      readWelcome(input, proofs.sender)
      body(input, output)
    } catch (e: IOException) {
      throw when {
        stopped -> TransferException(Failure.STOPPED, e)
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

  private fun readAnswer(input: DataInputStream, maxBytes: Int): JSONObject {
    val answer = Wire.readMessage(input, maxBytes)
    if (answer.optBoolean("ok")) return answer
    val refusal = Failure.entries.find { it.code == answer.optString("error") }
    throw TransferException(refusal ?: Failure.CONNECTION_LOST)
  }

  private fun readWelcome(input: DataInputStream, proof: ByteArray) {
    val welcome = readAnswer(input, Wire.MAX_WELCOME_BYTES)
    if (!MessageDigest.isEqual(Wire.fromHex(welcome.optString("proof")), proof)) {
      throw TransferException(Failure.WRONG_CODE)
    }
    if (files.isNotEmpty()) return // Reconnected. The offer behind a code never changes.

    senderName = displayName(welcome.optString("name"))
    val list = welcome.optJSONArray("files") ?: throw IOException("The welcome lists no files")
    files = List(list.length()) { index ->
      val file = list.optJSONObject(index) ?: throw IOException("Malformed file entry")
      IncomingFile(safeFileName(file.optString("name")), file.optLong("size", -1).takeIf { it >= 0 })
    }
  }

  private fun receiveFile(input: DataInputStream, buffer: ByteArray) {
    val file = files[received.size]
    val partial = partial ?: PartialFile(saving { createSink(file.name) }).also { partial = it }
    while (true) {
      when (val count = input.readInt()) {
        Wire.END_OF_FILE -> {
          return complete(file, ReceivedFile(file.name, partial.bytes, saving { partial.sink.finish() }))
        }
        Wire.UNREADABLE -> {
          discardPartial()
          return complete(file, ReceivedFile(file.name, 0, null))
        }
        in 1..buffer.size -> {
          input.readFully(buffer, 0, count)
          saving { partial.sink.write(buffer, count) }
          partial.bytes += count
          report()
        }
        else -> throw IOException("Chunk of $count bytes is out of range")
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

  private fun complete(file: IncomingFile, result: ReceivedFile) {
    received += result
    completeBytes += file.size ?: result.size
    partial = null
    report()
  }

  private fun report() = onProgress(completeBytes + (partial?.bytes ?: 0L), received.size)
}
