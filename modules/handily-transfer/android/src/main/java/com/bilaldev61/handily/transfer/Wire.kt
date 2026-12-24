package com.bilaldev61.handily.transfer

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * What the two phones say to each other. All of it travels inside one TLS connection.
 *
 * ```
 * receiver -> sender   hello     {"v":1, "id":"…", "name":"Galaxy A52", "proof":"…", "want":"files", "file":0, "offset":0}
 * sender -> receiver   welcome   {"ok":true, "name":"Pixel 7", "proof":"…", "files":[{"name":"a.jpg", "size":1024}]}
 * sender -> receiver   each file as chunks (length, bytes), closed by END_OF_FILE or UNREADABLE
 * receiver -> sender   RECEIVED, once everything is saved
 * ```
 *
 * A receiver first connects with `"want":"list"` to show what is on offer, and connects again with
 * `"want":"files"` once the person accepts. `file` and `offset` let it continue after a lost connection.
 */
internal object Wire {
  const val VERSION = 1

  const val WANT_LIST = "list"
  const val WANT_FILES = "files"

  /** The hello is read before the other side has proven anything, so it has to stay small. */
  const val MAX_HELLO_BYTES = 4 * 1024
  const val MAX_WELCOME_BYTES = 4 * 1024 * 1024

  const val CHUNK_BYTES = 64 * 1024
  const val END_OF_FILE = 0
  const val UNREADABLE = -1
  const val RECEIVED = 1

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
