package com.bilaldev61.handily.transfer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.content.IntentCompat
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.exception.Exceptions
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Connects the transfer code to JavaScript. `modules/handily-transfer/index.ts` documents each function. */
class HandilyTransferModule : Module() {
  private val context: Context by lazy {
    appContext.reactContext?.applicationContext ?: throw Exceptions.ReactContextLost()
  }
  private val network by lazy { LocalNetwork(context) }
  private val storage by lazy { PhoneStorage(context) }
  private val unfinished by lazy { UnfinishedTransfers(File(context.filesDir, "unfinished"), storage.downloads) }

  /** Runs one call at a time, in order. Otherwise a stop could overtake the start it was meant for. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val offerQueue = Dispatchers.IO.limitedParallelism(1)

  @Volatile
  private var offer: OfferServer? = null

  @Volatile
  private var browser: BrowserServer? = null

  @Volatile
  private var incoming: IncomingTransfer? = null
  private var sharedUris = emptyList<Uri>()

  /** Something was shared that cannot be sent, such as a link. */
  private var sharedNothing = false

  override fun definition() = ModuleDefinition {
    Name("HandilyTransfer")

    Events("onReceiverUpdate", "onCodeExpired", "onReceiveProgress", "onFilesShared", "onVisitorUpdate", "onBrowserFile", "onJoinExpired")

    AsyncFunction("startOffer") Coroutine { uris: List<String> ->
      withContext(offerQueue) { failing { startOffer(uris.map(Uri::parse)) } }
    }

    AsyncFunction("stopOffer") Coroutine { ->
      withContext(offerQueue) { stopOffer() }
    }

    AsyncFunction("startBrowserShare") Coroutine { uris: List<String>, canReceive: Boolean ->
      withContext(offerQueue) { failing { startBrowserShare(uris.map(Uri::parse), canReceive) } }
    }

    AsyncFunction("answerVisitor") Coroutine { id: String, isAllowed: Boolean ->
      withContext(offerQueue) { browser?.answer(id, isAllowed) }
    }

    AsyncFunction("stopBrowserShare") Coroutine { ->
      withContext(offerQueue) { stopBrowserShare() }
    }

    AsyncFunction("getHosts") { network.addresses() }

    // Functions start in the order they were called. Swapping `incoming` before going to another thread makes
    // sure that closing one transfer can never hit the one opened right after it.
    AsyncFunction("openTransfer") Coroutine { hosts: List<String>, port: Int, token: Int ->
      val previous = incoming
      val transfer = createTransfer(hosts, port, token)
      incoming = transfer
      withContext(Dispatchers.IO) {
        previous?.close()
        failing { open(transfer) }
      }
    }

    AsyncFunction("receiveFiles") Coroutine { ->
      withContext(Dispatchers.IO) { failing { receiveFiles() } }
    }

    AsyncFunction("closeTransfer") Coroutine { ->
      val transfer = incoming
      incoming = null
      withContext(Dispatchers.IO) { transfer?.close() }
      stopServiceWhenIdle()
    }

    AsyncFunction("getUnfinished") Coroutine { ->
      withContext(Dispatchers.IO) { unfinished.all().map { it.toMap() } }
    }

    AsyncFunction("deleteUnfinished") Coroutine { ids: List<String> ->
      withContext(Dispatchers.IO) {
        ids.forEach(unfinished::delete)
        // Otherwise the parts have to wait until the next transfer opens.
        if (incoming == null) cleanUp()
      }
    }

    AsyncFunction("findFiles") Coroutine { uris: List<String> ->
      withContext(Dispatchers.IO) {
        uris.map(Uri::parse).filter(storage::canOpen).map { storage.describe(it).toMap() }
      }
    }

    AsyncFunction("keepAccess") Coroutine { uris: List<String> ->
      withContext(Dispatchers.IO) { storage.keepAccess(uris.map(Uri::parse).toSet()) }
    }

    AsyncFunction("openFile") { uri: String -> openFile(Uri.parse(uri)) }

    AsyncFunction("pickFiles") Coroutine { types: List<String>, chosen: List<String> ->
      val uris = PickFilesActivity.pick(appContext.throwingActivity, types, chosen)
      withContext(Dispatchers.IO) { uris.map { storage.describe(it).toMap() } }
    }

    AsyncFunction("takeSharedFiles") Coroutine { ->
      // New ones arrive on the main thread too.
      val uris = withContext(Dispatchers.Main) { PickFilesActivity.takeUnclaimed().ifEmpty { takeSharedUris() } }
      withContext(Dispatchers.IO) { uris.map { storage.describe(it).toMap() } }
    }

    OnNewIntent { intent ->
      collectSharedFiles(intent)
      if (sharedUris.isNotEmpty() || sharedNothing) sendEvent("onFilesShared")
    }

    OnDestroy {
      thread {
        stopOffer()
        stopBrowserShare()
        incoming?.close()
      }
    }
  }

  private fun startOffer(uris: List<Uri>): Map<String, Any> {
    stopOffer()
    val hosts = network.addresses()
    if (hosts.isEmpty()) throw TransferException(Failure.NO_LOCAL_NETWORK)

    val files = uris.filter(storage::mayRead).map(storage::describe)
    require(files.isNotEmpty()) { "There are no files to offer" }
    val token = SecureRandom().nextInt(TOKENS)
    val codeKey = CodeKey(token)
    // Otherwise the first receiver has to wait for it.
    thread { codeKey.prepare() }
    val listener = Tls.listen()
    val throttle = ConcurrentHashMap<String, Long>()
    val receiving = mutableSetOf<String>() // The server reports one update at a time.
    val server = OfferServer(
      serverSocket = listener.socket,
      certificate = listener.certificate,
      codeKey = codeKey,
      deviceName = deviceName(),
      files = files.map { OfferedFile(it.name, it.size) { storage.open(it.uri) } },
      clock = SystemClock::elapsedRealtime,
      onCodeExpired = ::reportExpiredCode,
    ) { update ->
      val wasSending = receiving.isNotEmpty()
      if (update.state == ReceiverState.RECEIVING) receiving += update.id else receiving -= update.id
      if (receiving.isNotEmpty() != wasSending && offer != null) {
        TransferService.update(if (wasSending) READY_TO_SEND else "Sending files")
      }
      val now = SystemClock.elapsedRealtime()
      val isProgress = update.state == ReceiverState.RECEIVING && update.sentFiles < files.size
      if (isProgress && now - (throttle[update.id] ?: 0L) < EVENT_INTERVAL_MS) return@OfferServer
      throttle[update.id] = now
      TransferService.keepAwake(context)
      sendEvent("onReceiverUpdate", update.toMap())
    }
    server.start()
    offer = server
    TransferService.start(context, READY_TO_SEND)
    return mapOf("hosts" to hosts, "port" to listener.socket.localPort, "token" to token)
  }

  private fun reportExpiredCode(mayFinish: Boolean) {
    // The offer has closed itself unless a phone may still need it.
    if (offer?.closed == true && browser == null && incoming == null) TransferService.stop(context)
    sendEvent("onCodeExpired", mapOf("mayFinish" to mayFinish))
  }

  private fun stopOffer() {
    offer?.close()
    offer = null
    stopServiceWhenIdle()
  }

  private fun startBrowserShare(uris: List<Uri>, canReceive: Boolean): Map<String, Any> {
    stopBrowserShare()
    val hosts = network.addresses()
    if (hosts.isEmpty()) throw TransferException(Failure.NO_LOCAL_NETWORK)

    val files = uris.filter(storage::mayRead).map(storage::describe)
    require(files.isNotEmpty() || canReceive) { "There is nothing to do for a browser" }
    val ready = if (files.isEmpty()) "Ready to receive" else READY_TO_SEND
    val throttle = ConcurrentHashMap<String, Long>()
    val moving = ConcurrentHashMap<String, Movement>()
    var lastText = ready
    val socket = listenForBrowsers()
    val server = BrowserServer(
      serverSocket = socket,
      deviceName = deviceName(),
      files = files.map { OfferedFile(it.name, it.size) { storage.open(it.uri) } },
      inbox = if (canReceive) Inbox({ storage.downloads }, { storage.freeBytes }) else null,
      fonts = ::openFont,
      clock = SystemClock::elapsedRealtime,
      onJoinExpired = { sendEvent("onJoinExpired") },
      onFile = { file ->
        sendEvent(
          "onBrowserFile",
          mapOf(
            "visitorId" to file.visitor.id,
            "visitorName" to file.visitor.name,
            "name" to file.name,
            "size" to file.size?.toDouble(),
            "uri" to file.uri,
          ),
        )
      },
    ) { update ->
      val wasMoving = moving.containsKey(update.id)
      update.movement?.let { moving[update.id] = it } ?: moving.remove(update.id)
      val text = moving.values.firstOrNull()?.let { if (it.isSending) "Sending files" else "Receiving files" } ?: ready
      synchronized(throttle) {
        if (text != lastText && browser != null) TransferService.update(text)
        lastText = text
      }
      val now = SystemClock.elapsedRealtime()
      if (update.movement != null) {
        TransferService.keepAwake(context)
        if (wasMoving && now - (throttle[update.id] ?: 0L) < EVENT_INTERVAL_MS) return@BrowserServer
      }
      throttle[update.id] = now
      sendEvent("onVisitorUpdate", update.toMap())
    }
    server.start()
    browser = server
    TransferService.start(context, ready)
    return mapOf("hosts" to hosts, "port" to socket.localPort, "key" to server.key, "code" to server.code)
  }

  private fun stopBrowserShare() {
    browser?.close()
    browser = null
    stopServiceWhenIdle()
  }

  /** People may have to type the port, so it should be a short one. */
  private fun listenForBrowsers(): ServerSocket {
    for (port in BROWSER_PORTS) {
      try {
        return ServerSocket(port)
      } catch (_: IOException) {
        // Another app has it.
      }
    }
    return ServerSocket(0)
  }

  private fun openFont(name: String): InputStream? =
    if (name !in BROWSER_FONTS) null
    else try {
      context.assets.open("fonts/$name")
    } catch (_: IOException) {
      null // The page then uses one that the browser has.
    }

  private fun createTransfer(hosts: List<String>, port: Int, token: Int): IncomingTransfer {
    var lastEvent = 0L
    var wasConnected = true
    return IncomingTransfer(
      connect = { connectToAny(hosts, port) },
      codeKey = CodeKey(token),
      deviceName = deviceName(),
      downloads = storage.downloads,
      unfinished = unfinished,
    ) { progress ->
      val now = SystemClock.elapsedRealtime()
      if (progress.isConnected == wasConnected && now - lastEvent < EVENT_INTERVAL_MS) return@IncomingTransfer
      lastEvent = now
      wasConnected = progress.isConnected
      TransferService.keepAwake(context)
      sendEvent(
        "onReceiveProgress",
        mapOf(
          "receivedBytes" to progress.bytes.toDouble(),
          "receivedFiles" to progress.files,
          "isConnected" to progress.isConnected,
        ),
      )
    }
  }

  private fun open(transfer: IncomingTransfer): Map<String, Any> {
    transfer.open()
    cleanUp() // Every earlier transfer is over by now.
    return mapOf(
      "senderName" to transfer.senderName,
      "files" to transfer.files.map { mapOf("name" to it.name, "size" to it.size?.toDouble()) },
      "keptBytes" to transfer.keptBytes.toDouble(),
      "freeBytes" to (storage.freeBytes + unfinished.partBytes(except = transfer.keptLocations)).toDouble(),
    )
  }

  private fun cleanUp() {
    if (browser != null) return // It would take away what a browser is sending.
    try {
      unfinished.clean()
    } catch (_: RuntimeException) {
      // This only makes room, so it must never keep anyone from receiving files.
    }
  }

  private fun connectToAny(hosts: List<String>, port: Int): Connection {
    var lastError: IOException? = null
    for (host in hosts) {
      try {
        return Tls.connect(network.connect(host, port), host, port)
      } catch (e: IOException) {
        // Only a phone that is there can refuse. That says more than another address that leads nowhere.
        if ((e.cause as? ErrnoException)?.errno == OsConstants.ECONNREFUSED) lastError = NobodyThereException(e)
        else if (lastError !is NobodyThereException) lastError = e
      }
    }
    throw lastError ?: IOException("No address to connect to")
  }

  private fun receiveFiles(): List<Map<String, Any?>> {
    val transfer = incoming ?: throw TransferException(Failure.STOPPED)
    TransferService.start(context, "Receiving files")
    try {
      if (!transfer.hasStarted && transfer.missingBytes > storage.freeBytes) {
        unfinished.deleteParts(except = transfer.keptLocations)
      }
      return transfer.receive().map { mapOf("name" to it.name, "size" to it.size.toDouble(), "uri" to it.uri) }
    } finally {
      if (offer == null && browser == null) TransferService.stop(context)
    }
  }

  private fun stopServiceWhenIdle() {
    if (offer == null && browser == null && incoming == null) TransferService.stop(context)
  }

  private fun openFile(uri: Uri) {
    try {
      context.startActivity(storage.viewIntent(uri))
    } catch (e: ActivityNotFoundException) {
      throw CodedException("ERR_NO_APP", "No app can open this file", e)
    } catch (e: FileNotFoundException) {
      throw CodedException("ERR_FILE_GONE", "The file no longer exists", e)
    } catch (e: SecurityException) {
      throw CodedException("ERR_FILE_GONE", "The file can no longer be read", e)
    }
  }

  private fun takeSharedUris(): List<Uri> {
    collectSharedFiles(appContext.currentActivity?.intent)
    if (sharedNothing) {
      sharedNothing = false
      throw CodedException("ERR_NOTHING_TO_SEND", "Only files can be sent", null)
    }
    return sharedUris.also { sharedUris = emptyList() }
  }

  private fun collectSharedFiles(intent: Intent?) {
    // Reopening the app from recents repeats the original intent, but the right to read its files is gone.
    if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
    val uris = when (intent.action) {
      Intent.ACTION_SEND ->
        listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
      Intent.ACTION_SEND_MULTIPLE ->
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
      else -> return
    }
    intent.action = null // Take everything only once.
    sharedUris = uris.filter(storage::mayRead)
    sharedNothing = sharedUris.isEmpty()
  }

  /** The name from the settings. Some old phones have none, and a bare "SM-J510F" means nothing to most people. */
  private fun deviceName(): String {
    val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    if (!name.isNullOrBlank()) return name
    val maker = Build.MANUFACTURER.replaceFirstChar(Char::uppercase)
    return if (Build.MODEL.startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
  }

  private fun <T> failing(action: () -> T): T =
    try {
      action()
    } catch (e: TransferException) {
      throw CodedException(e.failure.code, e.cause?.message ?: e.failure.code, e)
    }

  private fun FileInfo.toMap() = mapOf("uri" to uri.toString(), "name" to name, "size" to size?.toDouble())

  private fun UnfinishedTransfer.toMap() = mapOf(
    "id" to id,
    "time" to time.toDouble(),
    "senderName" to senderName,
    "receivedBytes" to receivedBytes.toDouble(),
    "files" to files.mapIndexed { index, file ->
      mapOf("name" to file.name, "size" to file.size?.toDouble(), "uri" to complete[index])
    },
  )

  private fun ReceiverUpdate.toMap() = mapOf(
    "id" to id,
    "name" to name,
    "state" to state.name.lowercase(),
    "sentBytes" to sentBytes.toDouble(),
    "sentFiles" to sentFiles,
  )

  private fun VisitorUpdate.toMap() = mapOf(
    "id" to id,
    "name" to name,
    "number" to number,
    "state" to state.name.lowercase(),
    "movement" to movement?.let {
      mapOf(
        "direction" to if (it.isSending) "sending" else "receiving",
        "name" to it.name,
        "bytes" to it.bytes.toDouble(),
        "size" to it.size?.toDouble(),
      )
    },
  )

  private companion object {
    val BROWSER_PORTS = listOf(8080, 8081, 8888)
    val BROWSER_FONTS = setOf("AtkinsonHyperlegibleNext_400Regular.ttf", "AtkinsonHyperlegibleNext_800ExtraBold.ttf")

    /** 26 bits, which is what the code has room for. See `src/lib/code.ts`. */
    const val TOKENS = 1 shl 26

    /** Every event draws the progress anew, which is a lot of work for a cheap phone. */
    const val EVENT_INTERVAL_MS = 250L
    const val READY_TO_SEND = "Ready to send"
  }
}
