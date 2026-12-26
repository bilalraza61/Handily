package com.bilaldev61.handily.transfer

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps this app alive while files are on offer or on their way. Without it, Android freezes the app soon after
 * the person switches to another one, and the transfer hangs.
 */
class TransferService : Service() {
  /** Older phones slow the Wi-Fi down, or even turn it off, soon after the screen goes dark. */
  private val wifiLock by lazy {
    @Suppress("DEPRECATION") // Newer versions of Android decide for themselves and ignore this mode.
    applicationContext.getSystemService(WifiManager::class.java)
      .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "handily:transfer")
      .apply { setReferenceCounted(false) }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        notification(intent?.getStringExtra(EXTRA_TEXT)),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
      )
      wifiLock.acquire()
      running = this
    } catch (_: IllegalStateException) {
      // The person left the app in this very moment, and Android no longer allows it. See start().
      stopSelf()
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    running = null
    wifiLock.release()
  }

  private fun notification(text: String?): Notification {
    NotificationManagerCompat.from(this).createNotificationChannel(
      NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
        .setName("Transfers")
        .build(),
    )
    val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
      PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
    }
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_handily_notification)
      .setColor(SUN)
      .setContentTitle(text)
      .setContentIntent(openApp)
      .setOngoing(true)
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .build()
  }

  companion object {
    private const val CHANNEL_ID = "transfers"
    private const val NOTIFICATION_ID = 1
    private const val EXTRA_TEXT = "text"
    private const val AWAKE_MS = 30_000L
    private const val SUN = 0xFFFFB81C.toInt()

    /** Only used on the main thread. */
    private var running: TransferService? = null

    /**
     * Uses startService and not startForegroundService: a small transfer can be over before the service comes up,
     * and Android kills apps that stop a service started that way too early.
     */
    fun start(context: Context, text: String) {
      try {
        context.startService(Intent(context, TransferService::class.java).putExtra(EXTRA_TEXT, text))
      } catch (_: IllegalStateException) {
        // The app is in the background already. The transfer still works for as long as Android lets it run.
      }
    }

    /** Changes the text while the service runs. Starting it again could fail, because the app may be in the background. */
    fun update(text: String) {
      Handler(Looper.getMainLooper()).post {
        running?.run { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
      }
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, TransferService::class.java))
    }

    /** Call this while data is moving. The phone may go to sleep once the calls stop. */
    fun keepAwake(context: Context) = wakeLock(context).acquire(AWAKE_MS)

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    private fun wakeLock(context: Context) = wakeLock ?: synchronized(this) {
      wakeLock ?: context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "handily:transfer")
        .apply { setReferenceCounted(false) }
        .also { wakeLock = it }
    }
  }
}
