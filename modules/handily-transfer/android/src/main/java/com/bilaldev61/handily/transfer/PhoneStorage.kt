package com.bilaldev61.handily.transfer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

internal class FileInfo(val uri: Uri, val name: String, val size: Long?)

/** Reads the files a person picked and saves the ones they receive. */
internal class PhoneStorage(private val context: Context) {
  private val resolver = context.contentResolver

  val freeBytes: Long
    get() = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

  /**
   * Other apps can hand over any uri through the share sheet. Only content uris of other apps are accepted:
   * with a file uri, or one of our own, they could make this app give away its private files.
   */
  fun mayRead(uri: Uri): Boolean =
    uri.scheme == "content" && uri.authority?.startsWith(context.packageName) == false

  fun describe(uri: Uri): FileInfo {
    var name: String? = null
    var size: Long? = null
    try {
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
          if (!it.isNull(0)) name = it.getString(0)
          if (!it.isNull(1)) size = it.getLong(1)
        }
      }
    } catch (_: RuntimeException) {
      // Providers of other apps fail in all kinds of ways. Opening the file decides whether it can be sent.
    }
    return FileInfo(uri, name ?: uri.lastPathSegment ?: "file", size?.takeIf { it >= 0 })
  }

  fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())

  /** The file stays hidden from other apps until it is complete. */
  fun createDownload(name: String): FileSink {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, name)
      put(MediaStore.Downloads.MIME_TYPE, mimeTypeOf(name))
      put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Handily")
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = try {
      resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } catch (e: IllegalStateException) {
      throw IOException("Could not create $name", e)
    } ?: throw IOException("Could not create $name")
    val output = resolver.openOutputStream(uri) ?: throw IOException("Could not write $name")

    return object : FileSink {
      override fun write(bytes: ByteArray, count: Int) = output.write(bytes, 0, count)

      override fun finish(): String {
        output.close()
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri.toString()
      }

      override fun discard() {
        output.closeQuietly()
        resolver.delete(uri, null, null)
      }
    }
  }

  /** Throws [FileNotFoundException] when the file has been deleted since it was received. */
  fun viewIntent(uri: Uri): Intent {
    open(uri).close()
    return Intent(Intent.ACTION_VIEW)
      .setDataAndType(uri, resolver.getType(uri))
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  /**
   * Goes by the extension and ignores what the sender claims. When type and extension disagree, Android
   * appends another extension to the name.
   */
  private fun mimeTypeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
      ?: "application/octet-stream"
}
