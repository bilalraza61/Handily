package com.bilaldev61.handily.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps this app alive while files are on offer or on their way. Without it, Android freezes the app soon after
 * the person switches to another one, and the transfer hangs.
 */
class TransferService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      startForeground(
        NOTIFICATION_ID,
        notification(intent?.getStringExtra(EXTRA_TEXT)),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
      )
    } catch (_: IllegalStateException) {
      // The person left the app in this very moment, and Android no longer allows it. See start().
      stopSelf()
    }
    return START_NOT_STICKY
  }

  private fun notification(text: String?): Notification {
    val channel = NotificationChannel(CHANNEL_ID, "Transfers", NotificationManager.IMPORTANCE_LOW)
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

    val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
      PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
    }
    return Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_handily_notification)
      .setContentTitle(text)
      .setContentIntent(openApp)
      .setOngoing(true)
      .build()
  }

  companion object {
    private const val CHANNEL_ID = "transfers"
    private const val NOTIFICATION_ID = 1
    private const val EXTRA_TEXT = "text"
    private const val AWAKE_MS = 30_000L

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
