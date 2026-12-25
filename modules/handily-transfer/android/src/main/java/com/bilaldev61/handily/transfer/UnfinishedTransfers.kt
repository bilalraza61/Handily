package com.bilaldev61.handily.transfer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What has arrived of a transfer that stopped before everything was here. */
internal class UnfinishedTransfer(
  val id: String,
  val time: Long,
  val senderName: String,
  val files: List<IncomingFile>,
  /** The uris of complete files, by their position in [files]. */
  val complete: Map<Int, String>,
  /** The locations of files of which only the beginning is here. */
  val parts: Map<Int, String>,
  /** How much of [files] is here. */
  val receivedBytes: Long,
)

/** A file from an earlier transfer that seems to be on offer again. Only comparing the content can tell for sure. */
internal class KeptFile(val location: String, val bytes: Long, val isComplete: Boolean)

/**
 * Remembers what has arrived of every transfer until it is complete, so that it can continue even after Android has
 * closed the app. That works for a week, which is also how long Android 10 and later keep unfinished files.
 *
 * Each transfer has its own text file in [folder], which gets another line whenever something happens. That is quick
 * even with thousands of photos, and when the battery runs out, only the last line can break.
 */
internal class UnfinishedTransfers(
  private val folder: File,
  private val downloads: Downloads,
  private val now: () -> Long = System::currentTimeMillis,
) {
  /** The latest one first. */
  fun all(): List<UnfinishedTransfer> =
    folder.listFiles().orEmpty().mapNotNull(::read).sortedByDescending { it.time }

  /** Finds files of an [offer] of which something is here already, by their position in it. */
  fun find(offer: List<IncomingFile>): Map<Int, KeptFile> {
    val candidates = all()
      .flatMap { transfer ->
        transfer.complete.map { (index, uri) -> Triple(transfer.files[index], uri, true) } +
          transfer.parts.map { (index, location) -> Triple(transfer.files[index], location, false) }
      }
      .distinctBy { (_, location) -> location }
      .groupByTo(mutableMapOf()) { (file) -> file }

    val found = mutableMapOf<Int, KeptFile>()
    offer.forEachIndexed { index, file ->
      // Each one is only good for one file, even if two on offer have the same name and size.
      val sameFile = candidates[file] ?: return@forEachIndexed
      val best = sameFile
        .mapNotNull { (_, location, isComplete) -> downloads.size(location)?.let { KeptFile(location, it, isComplete) } }
        .filter { it.bytes > 0 && (!it.isComplete || it.bytes == file.size) }
        .maxByOrNull { it.bytes } ?: return@forEachIndexed
      sameFile.removeAll { (_, location) -> location == best.location }
      found[index] = best
    }
    return found
  }

  /** Starts to write down a transfer. It takes over the files that [find] found for it. */
  fun begin(senderName: String, files: List<IncomingFile>, kept: Map<Int, KeptFile>): Log {
    val earlier = all()
    folder.mkdirs()
    val log = Log(File(folder, UUID.randomUUID().toString()))
    val list = files.map { JSONObject().put("name", it.name).put("size", it.size ?: JSONObject.NULL) }
    log.write(JSONObject().put("sender", senderName).put("files", JSONArray(list)))
    for ((index, file) in kept) {
      if (file.isComplete) log.completed(index, file.location) else log.started(index, file.location)
    }

    val taken = kept.values.map { it.location }.toSet()
    for (transfer in earlier) {
      val takenParts = transfer.parts.filterValues { it in taken }.keys
      if (taken.containsAll(transfer.parts.values + transfer.complete.values)) delete(transfer.id)
      else takenParts.forEach { Log(File(folder, transfer.id)).gone(it) }
    }
    return log
  }

  /** Forgets a transfer. [clean] then deletes its parts. */
  fun delete(id: String) {
    File(folder, File(id).name).delete()
  }

  /** How much room [deleteParts] would make. */
  fun partBytes(except: Set<String>): Long =
    all().flatMap { it.parts.values }.toSet().minus(except).sumOf { downloads.size(it) ?: 0 }

  /** Makes room by giving up on unfinished files. Only call this while nothing is being received. */
  fun deleteParts(except: Set<String>) = downloads.deleteUnfinished(except)

  /**
   * Deletes everything that no transfer can go on with. Nobody gets to see such files, but they can be the reason why
   * the next ones do not fit. Only call this while nothing is being received.
   */
  fun clean() {
    folder.listFiles().orEmpty().filter { read(it) == null }.forEach(File::delete)
    downloads.deleteUnfinished(except = all().flatMap { it.parts.values }.toSet())
  }

  /** The notes about one transfer. Trouble with them must never get in the way of the transfer itself. */
  class Log internal constructor(private val file: File) {
    fun started(index: Int, location: String) = write(line(index).put("part", location))

    fun completed(index: Int, uri: String) = write(line(index).put("uri", uri))

    fun gone(index: Int) = write(line(index))

    /** For when everything is here, or nothing at all. */
    fun delete() {
      file.delete()
    }

    private fun line(index: Int) = JSONObject().put("file", index)

    internal fun write(line: JSONObject) {
      try {
        file.appendText("$line\n")
      } catch (_: IOException) {
        // The storage is full. Then the transfer is about to stop as well.
      }
    }
  }

  /** Null when there is nothing to go on with. */
  private fun read(file: File): UnfinishedTransfer? {
    val time = file.lastModified()
    if (now() - time > LIFETIME_MS) return null
    val lines = try {
      file.readLines().mapNotNull(::parse)
    } catch (_: IOException) {
      return null
    }
    val list = lines.firstOrNull()?.optJSONArray("files") ?: return null
    val files = List(list.length()) { index ->
      val entry = list.getJSONObject(index)
      IncomingFile(entry.getString("name"), if (entry.isNull("size")) null else entry.getLong("size"))
    }

    val complete = sortedMapOf<Int, String>()
    val parts = sortedMapOf<Int, String>()
    for (line in lines.drop(1)) {
      val index = line.optInt("file", -1)
      if (index !in files.indices) continue
      complete -= index
      parts -= index
      if (line.has("uri")) complete[index] = line.getString("uri")
      if (line.has("part")) parts[index] = line.getString("part")
    }
    val sizes = parts.mapValues { (_, location) -> downloads.size(location) ?: 0L }
    parts -= sizes.filterValues { it == 0L }.keys
    if (complete.isEmpty() && parts.isEmpty()) return null
    val receivedBytes = complete.keys.sumOf { files[it].size ?: 0L } + sizes.values.sum()
    return UnfinishedTransfer(file.name, time, lines.first().optString("sender"), files, complete, parts, receivedBytes)
  }

  private fun parse(line: String): JSONObject? =
    try {
      JSONObject(line)
    } catch (_: JSONException) {
      null
    }

  private companion object {
    val LIFETIME_MS = TimeUnit.DAYS.toMillis(7)
  }
}
