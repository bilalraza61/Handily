package com.bilaldev61.handily.transfer

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Opens Android's file picker and passes on what someone chooses there.
 *
 * Phones with little memory may close the app behind the picker. React Native then starts from scratch and never hears
 * of the result. This activity does not need React Native, so it gets the files in any case.
 */
class PickFilesActivity : Activity() {
  private var isAnswered = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState != null) return // The picker is still open.
    try {
      startActivityForResult(pickerIntent(intent.getStringArrayExtra(TYPES)), 0)
    } catch (e: ActivityNotFoundException) {
      isAnswered = true
      question?.answer?.completeExceptionally(e)
      finish()
    }
  }

  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    isAnswered = true
    // The right to read the files ends together with this activity, unless the one below gets it as well.
    setResult(resultCode, data)
    finish()

    val clip = data?.clipData
    val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOf(data?.data)
    PhoneStorage(applicationContext).rememberAccess(uris.filterNotNull())
    answer(uris.filterNotNull())
  }

  private fun answer(uris: List<Uri>) {
    val question = question
    if (question?.isAbandoned == false) {
      question.answer.complete(uris)
    } else {
      unclaimed = intent.getStringArrayExtra(CHOSEN).orEmpty().map(Uri::parse) + uris
      question?.answer?.complete(emptyList())
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    // Opening the app from the home screen closes the picker without a result.
    if (isFinishing && !isAnswered) question?.answer?.complete(emptyList())
  }

  private fun pickerIntent(types: Array<String>?) = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .setType("*/*")
    .putExtra(Intent.EXTRA_MIME_TYPES, types)
    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    // Up to Android 10, the picker hides the storage of the phone behind a menu, while its Downloads only lists what
    // browsers saved. Most files would seem to be missing. Android 10 changed the name of this option.
    .putExtra("android.content.extra.SHOW_ADVANCED", true)
    .putExtra("android.provider.extra.SHOW_ADVANCED", true)

  private class Question(from: Activity) {
    private val from = WeakReference(from)
    val answer = CompletableDeferred<List<Uri>>()

    /** Android can also close just the screen that asked. The one that replaces it knows nothing of the question. */
    val isAbandoned get() = from.get()?.isDestroyed != false
  }

  internal companion object {
    private const val TYPES = "types"
    private const val CHOSEN = "chosen"

    /** Android limits the size of an intent. */
    private const val MOST_CHOSEN = 1000

    // Both are only used on the main thread.
    private var question: Question? = null
    private var unclaimed = emptyList<Uri>()

    /** Returns nothing when the picker is already open, because someone tapped twice. */
    suspend fun pick(from: Activity, types: List<String>, chosen: List<String>): List<Uri> =
      withContext(Dispatchers.Main) {
        if (question != null) return@withContext emptyList()
        val asked = Question(from).also { question = it }
        try {
          val intent = Intent(from, PickFilesActivity::class.java)
            .putExtra(TYPES, types.toTypedArray())
            .putExtra(CHOSEN, chosen.take(MOST_CHOSEN).toTypedArray())
          // Only an activity that waits for a result can be given the right to read the files.
          from.startActivityForResult(intent, 0)
          asked.answer.await()
        } finally {
          question = null
        }
      }

    /** All files chosen so far, if the screen that asked for them was closed in the meantime. */
    fun takeUnclaimed(): List<Uri> = unclaimed.also { unclaimed = emptyList() }
  }
}
