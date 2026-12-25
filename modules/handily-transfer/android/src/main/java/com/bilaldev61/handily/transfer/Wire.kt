package com.bilaldev61.handily.transfer

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * What the two phones say to each other. All of it travels inside one TLS connection.
 *
 * ```
 * receiver -> sender   hello     {"v":2, "share":"…"}
 * sender -> receiver   answer    {"ok":true, "share":"…"}
 * receiver -> sender   request   {"proof":"…", "id":"…", "name":"Galaxy A52", "want":"files", "file":0, "offset":0}
 * sender -> receiver   welcome   {"ok":true, "proof":"…", "name":"Pixel 7", "files":[{"name":"a.jpg", "size":1024}], "compares":true}
 * sender -> receiver   each file as chunks (length, bytes), closed by END_OF_FILE or UNREADABLE
 * receiver -> sender   RECEIVED, once everything is saved
 * ```
 *
 * The shares and proofs are those of [Handshake]. The receiver has to prove itself first, so that the sender can
 * count wrong codes.
 *
 * A receiver first connects with `"want":"list"` to show what is on offer, and connects again with
 * `"want":"files"` once the person accepts. `file` and `offset` let it continue after a lost connection.
 *
 * A receiver that still has files from an earlier transfer can go on with them, even with another code. Nobody can
 * tell from the names whether they are the same, so both sides compare checksums first. This needs a sender that
 * `compares`, which version 1.1 of the app does not:
 *
 * ```
 * receiver -> sender   request   with "compare":true
 * receiver -> sender   kept      {"0":1024}, right after the welcome: how many bytes of which files are here
 * for each of these files, before its chunks:
 *   sender -> receiver   CHECKSUM and the checksum of the next COMPARED_BYTES, or of what is left of the kept bytes
 *   receiver -> sender   whether they are the same (a boolean). If so, the next block follows.
 *   sender -> receiver   END_OF_FILE if the file ends here, else MORE_OF_FILE. UNREADABLE ends the file at once.
 *   receiver -> sender   the position to go on from (a long)
 * ```
 */
internal object Wire {
  const val VERSION = 2

  const val WANT_LIST = "list"
  const val WANT_FILES = "files"

  /** For messages that are read before the other side has proven anything. */
  const val MAX_UNPROVEN_BYTES = 4 * 1024
  const val MAX_LIST_BYTES = 4 * 1024 * 1024

  const val CHUNK_BYTES = 64 * 1024
  const val END_OF_FILE = 0
  const val UNREADABLE = -1
  const val RECEIVED = 1

  const val CHECKSUM = -2
  const val MORE_OF_FILE = -3
  const val CHECKSUM_BYTES = 32
  const val COMPARED_BYTES = 4L * 1024 * 1024

  fun writeMessage(output: DataOutputStream, message: JSONObject) {
    val bytes = message.toString().toByteArray()
    output.writeInt(bytes.size)
    output.write(bytes)
    output.flush()
  }

  fun readMessage(input: DataInputStream, maxBytes: Int): JSONObject {
    val size = input.readInt()
    if (size !in 1..maxBytes) throw IOException("Message of $size bytes is out of range")
    val bytes = ByteArray(size)
    input.readFully(bytes)
    try {
      return JSONObject(String(bytes))
    } catch (e: JSONException) {
      throw IOException("Message is not valid JSON", e)
    }
  }

  fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

  fun fromHex(text: String): ByteArray =
    try {
      text.chunked(2) { it.toString().toInt(16).toByte() }.toByteArray()
    } catch (e: NumberFormatException) {
      throw IOException("Not a hexadecimal number", e)
    }
}

/** A piece of a file: how long it is, and its SHA-256. */
internal class Block(val bytes: Long, val checksum: ByteArray)

/** Reads the next [limit] bytes, or fewer if the stream ends before. */
internal fun InputStream.checksum(limit: Long, buffer: ByteArray): Block {
  val digest = MessageDigest.getInstance("SHA-256")
  var bytes = 0L
  while (bytes < limit) {
    val count = read(buffer, 0, minOf(buffer.size.toLong(), limit - bytes).toInt())
    if (count < 0) break
    digest.update(buffer, 0, count)
    bytes += count
  }
  return Block(bytes, digest.digest())
}

/** Why a transfer could not go on. [code] is what JavaScript sees. */
internal enum class Failure(val code: String) {
  NO_LOCAL_NETWORK("ERR_NO_LOCAL_NETWORK"),
  UNREACHABLE("ERR_UNREACHABLE"),
  WRONG_CODE("ERR_WRONG_CODE"),
  DIFFERENT_VERSION("ERR_DIFFERENT_VERSION"),
  CONNECTION_LOST("ERR_CONNECTION_LOST"),
  CANNOT_SAVE("ERR_CANNOT_SAVE"),
  STOPPED("ERR_STOPPED"),
}

internal class TransferException(val failure: Failure, cause: Throwable? = null) :
  IOException(failure.code, cause)
