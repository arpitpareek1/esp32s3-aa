// Written for MotoNav.
package com.motonav.link.aa

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Opt-in (Android's "notification access"): when RideCast closes, presses Stop on Android Auto's own "Head unit server
 * running" notification, because no app may stop that server directly. The manifest limits it to ongoing notifications
 * (Android 12+), it acts on that single one, and it is only bound while [LinkService][com.motonav.link.ble.LinkService] runs,
 * so it does not keep RideCast alive.
 */
class AaServerStopper : NotificationListenerService() {

    override fun onListenerConnected() {
        connected = this
        if (!wanted) release()
    }

    override fun onListenerDisconnected() {
        connected = null
    }

    private fun release() {
        connected = null
        runCatching { requestUnbind() }
    }

    private fun pressStop() {
        val server = activeNotifications.orEmpty().firstOrNull {
            it.packageName == GEARHEAD && it.notification.extras.getCharSequence("android.text")?.contains("head unit server", true) == true
        }
        val stop = server?.notification?.actions?.singleOrNull()?.actionIntent
        if (stop == null) { AaLog.i("AaServerStopper: the server's notification is not there"); return }
        try {
            stop.send()
            AaLog.i("AaServerStopper: Android Auto's head unit server stopped")
        } catch (e: PendingIntent.CanceledException) {
            AaLog.w("AaServerStopper: ${e.message}")
        }
    }

    companion object {
        private const val GEARHEAD = "com.google.android.projection.gearhead"
        @Volatile private var connected: AaServerStopper? = null
        @Volatile private var wanted = false

        private fun component(context: Context) = ComponentName(context, AaServerStopper::class.java)

        fun isEnabled(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))

        /** RideCast starts running: be ready to stop the server later. */
        fun prepare(context: Context) {
            wanted = true
            if (isEnabled(context) && connected == null) runCatching { requestRebind(component(context)) }
        }

        /** RideCast closes. */
        fun stopServer() {
            wanted = false
            val service = connected ?: return
            runCatching { service.pressStop() }.onFailure { AaLog.w("AaServerStopper: $it") }
            service.release()
        }

        fun openSettingsScreen(context: Context) {
            val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val own = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else list
            runCatching { context.startActivity(own) }.onFailure { context.startActivity(list) }
        }
    }
}
