package com.bilaldev61.handily.transfer

import java.net.InetAddress

// Everything the other phone sends is untrusted input, including names. These helpers make it safe to use.

/** File systems allow 255 bytes. The rest is for what phones add, such as a number for the next copy. */
private const val MAX_FILE_NAME_BYTES = 200
private const val MAX_DEVICE_NAME_LENGTH = 40
private const val MAX_EXTENSION_LENGTH = 12

/** Only phones on the same network get an answer, even if this one can also be reached from elsewhere. */
internal val InetAddress.isLocal: Boolean
  get() = isSiteLocalAddress || isLoopbackAddress

/** Reads an address like 192.168.1.23. Anything else gives null, and nothing is ever looked up on the internet. */
internal fun parseAddress(text: String): InetAddress? {
  val parts = text.split('.').map { part -> part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null }
  return if (parts.size == 4) InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() }) else null
}

/** A name that stays inside the download folder and that every file system accepts. */
internal fun safeFileName(name: String): String {
  val clean = name
    .substringAfterLast('/')
    .substringAfterLast('\\')
    .filterNot { it.isUnsafe || it in "<>:\"|?*" }
    .trim()
    .trimStart('.')
  if (clean.isEmpty()) return "file"
  if (clean.toByteArray().size <= MAX_FILE_NAME_BYTES) return clean

  val extension = clean.substringAfterLast('.', "").take(MAX_EXTENSION_LENGTH)
  val suffix = if (extension.isEmpty()) "" else ".$extension"
  return clean.takeBytes(MAX_FILE_NAME_BYTES - suffix.toByteArray().size) + suffix
}

/** The longest beginning that fits into [limit] bytes without cutting a character in half. */
private fun String.takeBytes(limit: Int): String {
  var bytes = 0
  var end = 0
  while (end < length) {
    val next = end + Character.charCount(codePointAt(end))
    bytes += substring(end, next).toByteArray().size
    if (bytes > limit) break
    end = next
  }
  return take(end)
}

internal fun displayName(name: String): String =
  name.filterNot { it.isUnsafe }.trim().take(MAX_DEVICE_NAME_LENGTH).ifEmpty { "Another phone" }

/** Control characters, and the invisible ones that can make "exe.jpg" out of "gpj.exe". */
private val Char.isUnsafe: Boolean
  get() = isISOControl() || category == CharCategory.FORMAT
