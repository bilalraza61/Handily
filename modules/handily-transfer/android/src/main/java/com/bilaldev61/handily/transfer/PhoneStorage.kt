package com.bilaldev61.handily.transfer

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

internal class FileInfo(val uri: Uri, val name: String, val size: Long?)

/** Lets the app that opens a received file read it, up to Android 9. */
class ReceivedFilesProvider : FileProvider()

/** Reads the files a person picked and saves the ones they receive. */
internal class PhoneStorage(private val context: Context) {
  private val resolver = context.contentResolver

  val freeBytes: Long
    get() = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

  private val receivedFiles = "${context.packageName}.received"

  /** Up to Android 9 there is no collection of downloads, and apps write to the folder itself. */
  @Suppress("DEPRECATION")
  private val folder
    get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)

  /**
   * Other apps can hand over any uri through the share sheet. Only content uris of other apps are accepted, and
   * files that were received earlier: with a file uri, or any other one of our own, they could make this app give
   * away its private files.
   */
  fun mayRead(uri: Uri): Boolean {
    // Android accepts a user id in front of the authority, as in content://0@com.example.files/1.
    val authority = uri.authority?.substringAfterLast('@') ?: return false
    return uri.scheme == "content" && (authority == receivedFiles || !authority.startsWith(context.packageName))
  }

  fun describe(uri: Uri): FileInfo {
    val (name, size) = ask(uri, OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    // Up to Android 9, the media collection knows where documents and archives are, but not what they are called.
    val path = if (name == null) ask(uri, MediaStore.MediaColumns.DATA).single() else null
    return FileInfo(
      uri,
      name ?: path?.substringAfterLast('/') ?: makeUpName(uri),
      size?.toLongOrNull()?.takeIf { it >= 0 },
    )
  }

  /** What the app that provides the file says about it, with null for everything it does not answer. */
  private fun ask(uri: Uri, vararg columns: String): List<String?> {
    try {
      resolver.query(uri, columns, null, null, null)?.use { row ->
        if (row.moveToFirst()) return columns.map { row.getColumnIndex(it).takeIf { i -> i >= 0 }?.let(row::getString) }
      }
    } catch (_: RuntimeException) {
      // Providers of other apps fail in all kinds of ways. Opening the file decides whether it can be sent.
    }
    return columns.map { null }
  }

  /** Has the right extension at least. Without one, no app on the other phone would open the file. */
  private fun makeUpName(uri: Uri): String {
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri))
    return listOfNotNull(uri.lastPathSegment?.substringAfterLast('/') ?: "file", extension).joinToString(".")
  }

  fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())

  /**
   * Removes what is left of a transfer that ended together with the app, for example because the battery was empty.
   * Nobody gets to see such a file, but it can be the reason why the next ones do not fit.
   */
  fun deleteUnfinished() {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        unfinishedInCollection().forEach { resolver.delete(it, null, null) }
      } else {
        folder.listFiles { file -> file.name.startsWith(UNFINISHED) }?.forEach(File::delete)
      }
    } catch (_: RuntimeException) {
      // This only makes room, so it must never keep anyone from receiving files.
    }
  }

  /** Android itself removes these after a week. It does not show us the ones of other apps. */
  @RequiresApi(Build.VERSION_CODES.Q)
  private fun unfinishedInCollection(): List<Uri> {
    val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    // What replaces this function needs Android 11.
    @Suppress("DEPRECATION") val all = MediaStore.setIncludePending(downloads)
    val isUnfinished = "${MediaStore.Downloads.IS_PENDING} = 1"
    return resolver.query(all, arrayOf(MediaStore.Downloads._ID), isUnfinished, null, null)?.use { row ->
      generateSequence { row.takeIf { it.moveToNext() }?.getLong(0) }
        .map { ContentUris.withAppendedId(downloads, it) }
        .toList()
    }.orEmpty()
  }

  /** The file stays hidden from other apps until it is complete. */
  fun createDownload(name: String): FileSink =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createInCollection(name) else createInFolder(name)

  /**
   * Android numbers files of the same name, but gives up after 31 copies. Android 10 does so when the file is
   * created, later versions when it is published. From then on the time makes the name unique.
   */
  @RequiresApi(Build.VERSION_CODES.Q)
  private fun createInCollection(name: String): FileSink {
    val uniqueName = "${System.currentTimeMillis()} $name"
    val uri = insertIntoCollection(name)
      ?: insertIntoCollection(uniqueName)
      ?: throw IOException("Could not create $name")
    val output = resolver.openOutputStream(uri) ?: throw IOException("Could not write $name")

    return object : FileSink {
      override fun write(bytes: ByteArray, count: Int) = output.write(bytes, 0, count)

      override fun finish(): String {
        output.close()
        if (!publish(uri, null) && !publish(uri, uniqueName)) throw IOException("Could not publish $name")
        return uri.toString()
      }

      override fun discard() {
        output.closeQuietly()
        resolver.delete(uri, null, null)
      }
    }
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun insertIntoCollection(name: String): Uri? {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, name)
      put(MediaStore.Downloads.MIME_TYPE, mimeTypeOf(name))
      put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    return try {
      resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } catch (_: IllegalStateException) {
      null
    }
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun publish(uri: Uri, newName: String?): Boolean {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.IS_PENDING, 0)
      if (newName != null) put(MediaStore.Downloads.DISPLAY_NAME, newName)
    }
    return try {
      resolver.update(uri, values, null, null) > 0
    } catch (_: IllegalStateException) {
      false
    }
  }

  private fun createInFolder(name: String): FileSink {
    folder.mkdirs()
    val unfinished = File.createTempFile(UNFINISHED, null, folder)
    val output = unfinished.outputStream()

    return object : FileSink {
      override fun write(bytes: ByteArray, count: Int) = output.write(bytes, 0, count)

      override fun finish(): String {
        output.close()
        val file = reserveName(folder, name)
        if (!unfinished.renameTo(file)) {
          file.delete()
          throw IOException("Could not rename to $file")
        }
        // Without this, photos and videos would not show up in the gallery until the phone restarts.
        MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
        return FileProvider.getUriForFile(context, receivedFiles, file).toString()
      }

      override fun discard() {
        output.closeQuietly()
        unfinished.delete()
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

  private companion object {
    /** Inside Downloads. `handily_received_files.xml` has to name the same one. */
    const val FOLDER = "Handily"

    /** The dot hides the file. */
    const val UNFINISHED = ".handily-"
  }
}

/**
 * Takes the first name that is still free: `film.mp4`, `film (1).mp4`, `film (2).mp4` and so on.
 *
 * Creating a file has to fail when it is already there. The shared storage of Android 7 breaks this rule for files it
 * has not looked at for a while, and the new file would replace the old one. Asking for the file first prevents that.
 */
internal fun reserveName(folder: File, name: String, create: (File) -> Boolean = File::createNewFile): File {
  val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
  return generateSequence(0) { it + 1 }
    .map { File(folder, if (it == 0) name else "${name.take(dot)} ($it)${name.drop(dot)}") }
    .first { !it.exists() && create(it) }
}
