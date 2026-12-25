package com.bilaldev61.handily.transfer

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

  val downloads: Downloads by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) CollectionDownloads(resolver, FOLDER) else folderDownloads()
  }

  private fun folderDownloads(): Downloads {
    @Suppress("DEPRECATION")
    val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
    return FolderDownloads(
      folder,
      publish = { file ->
        // Without this, photos and videos would not show up in the gallery until the phone restarts.
        MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
        FileProvider.getUriForFile(context, receivedFiles, file).toString()
      },
      find = { uri -> File(folder, Uri.parse(uri).lastPathSegment.orEmpty()) },
    )
  }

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

  /** Whether this app can still open the file. */
  fun canOpen(uri: Uri): Boolean =
    try {
      mayRead(uri) && resolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
    } catch (_: IOException) {
      false
    } catch (_: RuntimeException) {
      false // No permission, or the app that provides the file is gone.
    }

  /** Gives up the lasting right to read any files but [uris]. */
  fun keepAccess(uris: Set<Uri>) {
    resolver.persistedUriPermissions.map { it.uri }.filter { it !in uris }.forEach { uri ->
      try {
        resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      } catch (_: SecurityException) {
        // Android has already taken it back.
      }
    }
  }

  /** Asks Android to remember that this app may read files a person has just picked. */
  fun rememberAccess(uris: List<Uri>) = uris.take(MAX_LASTING_PERMISSIONS).forEach { uri ->
    try {
      resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: SecurityException) {
      // Not every app that provides files offers this. Then the person has to pick them again.
    }
  }

  /** Throws [FileNotFoundException] when the file has been deleted since it was received. */
  fun viewIntent(uri: Uri): Intent {
    open(uri).close()
    return Intent(Intent.ACTION_VIEW)
      .setDataAndType(uri, resolver.getType(uri))
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  private companion object {
    /** Inside Downloads. `handily_received_files.xml` has to name the same one. */
    const val FOLDER = "Handily"

    /** Android itself remembers only this many, and up to Android 10 even fewer. */
    const val MAX_LASTING_PERMISSIONS = 512
  }
}
