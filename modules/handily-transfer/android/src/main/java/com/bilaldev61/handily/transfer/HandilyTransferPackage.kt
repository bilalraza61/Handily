package com.bilaldev61.handily.transfer

import android.app.Activity
import android.content.Context
import android.content.Intent
import expo.modules.core.interfaces.Package
import expo.modules.core.interfaces.ReactActivityLifecycleListener

/** Expo finds this class by its name. */
class HandilyTransferPackage : Package {
  override fun createReactActivityLifecycleListeners(activityContext: Context?): List<ReactActivityLifecycleListener> =
    listOf(LatestIntent(activityContext as? Activity))
}

/**
 * Phones with little memory close the app as soon as it is in the background. Sharing a file to it, or opening a link,
 * then starts it again with the intent from back then. The new one follows right after, but React Native is not ready
 * yet and drops it. Here it is kept for when JavaScript asks.
 */
private class LatestIntent(private val activity: Activity?) : ReactActivityLifecycleListener {
  override fun onNewIntent(intent: Intent?): Boolean {
    if (intent != null) activity?.intent = intent
    return false
  }
}
