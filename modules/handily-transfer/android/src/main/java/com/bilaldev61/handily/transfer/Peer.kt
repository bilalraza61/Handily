package com.bilaldev61.handily.transfer

import java.net.InetAddress

// Everything the other phone sends is untrusted input, including names. These helpers make it safe to use.

private const val MAX_FILE_NAME_LENGTH = 120
private const val MAX_DEVICE_NAME_LENGTH = 40
private const val MAX_EXTENSION_LENGTH = 12

/** Only phones on the same network get an answer, even if this one can also be reached from elsewhere. */
internal val InetAddress.isLocal: Boolean
  get() = isSiteLocalAddress || isLoopbackAddress

/** A name that stays inside the download folder and that every file system accepts. */
internal fun safeFileName(name: String): String {
  val clean = name
    .substringAfterLast('/')
    .substringAfterLast('\\')
    .filterNot { it.isUnsafe || it in "<>:\"|?*" }
    .trim()
    .trimStart('.')
  if (clean.isEmpty()) return "file"
  if (clean.length <= MAX_FILE_NAME_LENGTH) return clean

  val extension = clean.substringAfterLast('.', "").take(MAX_EXTENSION_LENGTH)
  val suffix = if (extension.isEmpty()) "" else ".$extension"
  return clean.take(MAX_FILE_NAME_LENGTH - suffix.length) + suffix
}

internal fun displayName(name: String): String =
  name.filterNot { it.isUnsafe }.trim().take(MAX_DEVICE_NAME_LENGTH).ifEmpty { "Another phone" }

/** Control characters, and the invisible ones that can make "exe.jpg" out of "gpj.exe". */
private val Char.isUnsafe: Boolean
  get() = isISOControl() || category == CharCategory.FORMAT
