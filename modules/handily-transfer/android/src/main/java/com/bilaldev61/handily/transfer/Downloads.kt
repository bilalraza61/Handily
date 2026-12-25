package com.bilaldev61.handily.transfer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Saves received files. Other apps do not get to see a file until it is complete.
 *
 * A location tells where a file is, whether complete or not. It still works after the app was closed.
 */
internal interface Downloads {
  fun create(name: String): FileSink

  /** Goes on with an unfinished file after its first [bytes], and drops whatever comes after them. */
  fun reopen(location: String, name: String, bytes: Long): FileSink

  fun read(location: String): InputStream

  /** Null when the file is gone. */
  fun size(location: String): Long?

  /** Deletes the unfinished files that nobody needs any more. */
  fun deleteUnfinished(except: Set<String>)
}

/** Where one incoming file is written. Exactly one of [finish], [pause] and [discard] ends it. */
internal interface FileSink {
  val location: String

  fun write(bytes: ByteArray, count: Int)

  /** Makes the file visible to other apps and returns its uri, which is its location from now on. */
  fun finish(): String

  /** Keeps what is here, so that [Downloads.reopen] can go on with it. */
  fun pause()

  fun discard()
}

/**
 * For Android 10 and later. Android itself deletes files that stay unfinished for a week.
 *
 * Every location is a uri.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class CollectionDownloads(private val resolver: ContentResolver, private val folder: String) : Downloads {
  private val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI

  /**
   * Android numbers files of the same name, but gives up after 31 copies. Android 10 does so when the file is
   * created, later versions when it is published. From then on the time makes the name unique.
   */
  override fun create(name: String): FileSink {
    val uri = insert(name) ?: insert(uniqueName(name)) ?: throw IOException("Could not create $name")
    return Sink(uri, name, resolver.openOutputStream(uri) ?: throw IOException("Could not write $name"))
  }

  override fun reopen(location: String, name: String, bytes: Long): FileSink {
    val uri = Uri.parse(location)
    val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Could not go on with $name")
    return Sink(uri, name, ParcelFileDescriptor.AutoCloseOutputStream(descriptor).startingAt(bytes))
  }

  override fun read(location: String): InputStream =
    resolver.openInputStream(Uri.parse(location)) ?: throw FileNotFoundException(location)

  override fun size(location: String): Long? =
    try {
      resolver.openFileDescriptor(Uri.parse(location), "r")?.use { it.statSize }?.takeIf { it >= 0 }
    } catch (_: IOException) {
      null
    } catch (_: RuntimeException) {
      null // After the app was installed anew, its earlier files belong to nobody.
    }

  /** Android does not show us the ones of other apps. */
  override fun deleteUnfinished(except: Set<String>) {
    // What replaces this function needs Android 11.
    @Suppress("DEPRECATION") val all = MediaStore.setIncludePending(downloads)
    val isUnfinished = "${MediaStore.Downloads.IS_PENDING} = 1"
    val uris = resolver.query(all, arrayOf(MediaStore.Downloads._ID), isUnfinished, null, null)?.use { row ->
      generateSequence { row.takeIf { it.moveToNext() }?.getLong(0) }
        .map { ContentUris.withAppendedId(downloads, it) }
        .toList()
    }.orEmpty()
    uris.filter { it.toString() !in except }.forEach { resolver.delete(it, null, null) }
  }

  private inner class Sink(private val uri: Uri, private val name: String, private val output: java.io.OutputStream) :
    FileSink {
    override val location = uri.toString()

    override fun write(bytes: ByteArray, count: Int) = output.write(bytes, 0, count)

    override fun finish(): String {
      output.close()
      if (!publish(uri, null) && !publish(uri, uniqueName(name))) throw IOException("Could not publish $name")
      return location
    }

    override fun pause() = output.closeQuietly()

    override fun discard() {
      output.closeQuietly()
      resolver.delete(uri, null, null)
    }
  }

  private fun uniqueName(name: String) = "${System.currentTimeMillis()} $name"

  private fun insert(name: String): Uri? {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, name)
      put(MediaStore.Downloads.MIME_TYPE, mimeTypeOf(name))
      put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$folder")
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    return try {
      resolver.insert(downloads, values)
    } catch (_: IllegalStateException) {
      null
    }
  }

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

  /**
   * Goes by the extension and ignores what the sender claims. When type and extension disagree, Android
   * appends another extension to the name.
   */
  private fun mimeTypeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
      ?: "application/octet-stream"
}

/**
 * For Android 9 and earlier, where there is no collection of downloads and apps write to the [folder] itself.
 *
 * The location of an unfinished file is its path, and that of a complete one the uri that [publish] gives it. [find]
 * turns that uri back into the file.
 */
internal class FolderDownloads(
  private val folder: File,
  private val publish: (File) -> String,
  private val find: (uri: String) -> File,
  /** Has to replace an empty file of the new name, which Android does and Windows, where the tests run, does not. */
  private val rename: (from: File, to: File) -> Boolean = File::renameTo,
) : Downloads {
  override fun create(name: String): FileSink {
    folder.mkdirs()
    val file = File.createTempFile(UNFINISHED, null, folder)
    return Sink(file, name, file.outputStream())
  }

  override fun reopen(location: String, name: String, bytes: Long): FileSink {
    val file = File(location)
    if (!file.exists()) throw FileNotFoundException(location)
    return Sink(file, name, FileOutputStream(file, true).startingAt(bytes))
  }

  override fun read(location: String): InputStream = fileAt(location).inputStream()

  override fun size(location: String): Long? = fileAt(location).takeIf(File::isFile)?.length()

  override fun deleteUnfinished(except: Set<String>) {
    folder.listFiles { file -> file.name.startsWith(UNFINISHED) && file.path !in except }?.forEach(File::delete)
  }

  private fun fileAt(location: String) = File(location).takeIf(File::isAbsolute) ?: find(location)

  private inner class Sink(private val file: File, private val name: String, private val output: FileOutputStream) :
    FileSink {
    override val location: String = file.path

    override fun write(bytes: ByteArray, count: Int) = output.write(bytes, 0, count)

    override fun finish(): String {
      output.close()
      val target = reserveName(folder, name)
      if (!rename(file, target)) {
        target.delete()
        throw IOException("Could not rename to $target")
      }
      return publish(target)
    }

    override fun pause() = output.closeQuietly()

    override fun discard() {
      output.closeQuietly()
      file.delete()
    }
  }

  private companion object {
    /** The dot hides the file. */
    const val UNFINISHED = ".handily-"
  }
}

private fun FileOutputStream.startingAt(bytes: Long): FileOutputStream {
  try {
    channel.truncate(bytes).position(bytes)
    return this
  } catch (e: IOException) {
    closeQuietly()
    throw e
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
