package com.motonav.link.ble

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.motonav.link.R
import com.motonav.link.aa.AaServerStopper
import com.motonav.link.aa.AaSession
import com.motonav.link.aa.AaState
import com.motonav.link.aa.EspLinkState
import com.motonav.link.system.SystemState
import com.motonav.link.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app running, with a notification, while the display is in use. Without it Android freezes the app once
 * the phone is locked. When the display or Android Auto has been gone for [CLOSE_AFTER_MS] and RideCast is not on
 * screen, it closes the link and stops; opening the app connects again. The notification's Stop button does it at once.
 * Android Auto's server is closed with it, if the user allowed that ([AaServerStopper]).
 */
class LinkService : Service() {

    companion object {
        private const val TAG = "LinkService"
        private const val CHANNEL_ID = "running"
        private const val OLD_CHANNEL_ID = "link" // was hidden (importance MIN), which cannot be raised later
        private const val NOTIFICATION_ID = 2
        private const val ACTION_STOP = "com.motonav.link.STOP"

        /** Long enough for the display to restart with the bike. */
        private const val CLOSE_AFTER_MS = 2 * 60_000L

        /** Call while the activity is visible: Android blocks these starts from the background. */
        fun start(context: Context) {
            if (BleLink.state.value.targetAddress == null) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
            ) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, LinkService::class.java))
            } catch (e: RuntimeException) { // e.g. not allowed right now
                Log.w(TAG, "start", e)
            }
        }
    }

    private enum class Status(val text: String) {
        LIVE("Showing Android Auto on your display"),
        WAITING("Waiting for the display and Android Auto"),
        CLOSING("Not connected. Closes in 2 minutes unless it comes back."),
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BleLink.pause()
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        createChannel()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(Status.WAITING), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            Log.w(TAG, "startForeground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        AaServerStopper.prepare(this)
        scope.launch {
            BleLink.state.map { it.targetAddress }.distinctUntilChanged().collect { if (it == null) stopSelf() }
        }
        scope.launch {
            combine(
                BleLink.state.map { it.connection == ConnectionState.CONNECTED },
                AaSession.link.status.map { it.state == AaState.ACTIVE },
                AaSession.esp.status.map { it.state == EspLinkState.CONNECTED },
                SystemState.appVisible,
            ) { display, androidAuto, picture, visible ->
                if (display && androidAuto && picture) Status.LIVE else if (visible) Status.WAITING else Status.CLOSING
            }.distinctUntilChanged().collectLatest { status ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(status))
                if (status != Status.CLOSING) return@collectLatest
                // By the clock: a plain delay stands still while the phone sleeps.
                val end = SystemClock.elapsedRealtime() + CLOSE_AFTER_MS
                while (SystemClock.elapsedRealtime() < end) delay(5_000)
                Log.i(TAG, "nothing connected, closing")
                BleLink.pause() // forgets the target, which stops this service (above)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        running = false
        // After the session has said goodbye; not if RideCast was opened again meanwhile.
        Handler(Looper.getMainLooper()).postDelayed({ if (BleLink.state.value.targetAddress == null) AaServerStopper.stopServer() }, 1_500)
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(OLD_CHANNEL_ID)
        // LOW: no sound, but its icon stays in the status bar.
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.channel_running), NotificationManager.IMPORTANCE_LOW))
    }

    private fun buildNotification(status: Status): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, LinkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("RideCast is running")
            .setContentText(status.text)
            .setContentIntent(openApp)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
