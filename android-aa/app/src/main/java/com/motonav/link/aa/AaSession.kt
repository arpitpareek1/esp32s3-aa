// Written for MotoNav.
package com.motonav.link.aa

import android.content.Context
import com.motonav.link.ble.BleLink
import com.motonav.link.ble.ConnectionState
import com.motonav.link.settings.AppSettings
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Owns the Android Auto link and the Wi-Fi link to the ESP32. They run while the ESP32 is connected over
 * BLE and the user has switched "Show Android Auto on the ESP32" on, and stop when either goes away.
 */
object AaSession {
    /** Newest encoded frame, for the test screen's preview. */
    val latest = AtomicReference<ByteArray?>(null)
    lateinit var esp: EspWifiLink
        private set
    lateinit var link: AaLink
        private set

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var wantedRunning = false
    private var starting = false
    private var lastServerTry = 0L

    /**
     * Android Auto's head unit server is off (it stops when MotoNav is killed). Open Android Auto's settings, where the
     * accessibility helper (if enabled) presses "Start head unit server"; the dial loop is paused meanwhile, because dialling
     * during the restart wedges the server.
     */
    private fun watchServer() = scope.launch {
        var offSince = 0L
        var opened = false // for the user to switch it on by hand: once per connection, not again and again
        while (true) {
            kotlinx.coroutines.delay(1000)
            val now = System.currentTimeMillis()
            val off = wantedRunning && !starting && link.status.value.state == AaState.SERVER_OFF
            if (!wantedRunning || link.status.value.state == AaState.ACTIVE) opened = false
            if (!off) { offSince = 0; continue }
            if (offSince == 0L) offSince = now
            if (now - offSince < 4000 || now - lastServerTry < 30_000) continue
            if (!com.motonav.link.system.SystemState.appVisible.value) continue // only while the user is looking at MotoNav
            if (com.motonav.link.update.Updater.state.value.work != null) continue
            lastServerTry = now
            val helper = AaServerStarter.isEnabled(app) && AaServerStarter.running
            if (helper) {
                starting = true
                link.stop()
                AaServerStarter.wanted = true
                AaServerStarter.onStarted = {
                    scope.launch {
                        kotlinx.coroutines.delay(6000)
                        finishStart()
                    }
                }
                if (!AaServerStarter.openAndroidAutoSettings(app)) finishStart()
                scope.launch { kotlinx.coroutines.delay(25_000); if (starting) finishStart() }
            } else if (!opened) {
                opened = true
                AaServerStarter.openAndroidAutoSettings(app) // the user switches the server on by hand
            }
        }
    }

    private fun finishStart() {
        AaServerStarter.wanted = false
        AaServerStarter.onStarted = null
        starting = false
        if (wantedRunning) link.start()
    }

    fun init(context: Context) {
        app = context.applicationContext
        esp = EspWifiLink(app)
        watchServer()
        link = AaLink(app, onJpeg = { latest.set(it); esp.send(it) })
        link.setNight(AppSettings.isDark())
        link.config = AaConfig(density = AppSettings.aaDpi.value)
        scope.launch {
            AppSettings.tune.collect { link.jpegQuality = it.quality; link.jpegMaxFps = it.fps; link.jpegSharpen = it.sharpen; link.jpegBrightness = it.brightness }
        }
        // Theme and text size: night follows light/dark at once; a new size needs a new session.
        scope.launch {
            AppSettings.theme.collect { link.setNight(AppSettings.isDark()) }
        }
        scope.launch {
            AppSettings.aaDpi.collect { dpi ->
                if (link.config.density == dpi) return@collect
                link.config = AaConfig(density = dpi)
                if (wantedRunning && !starting) {
                    link.stop()
                    kotlinx.coroutines.delay(1500)
                    if (wantedRunning && !starting) link.start()
                }
            }
        }
        scope.launch {
            combine(BleLink.state.map { it.connection == ConnectionState.CONNECTED }, link.status.map { it.state == AaState.ACTIVE }) { c, a -> c && a }
                .distinctUntilChanged()
                .collect { BleLink.lowLatency = it }
        }
        scope.launch {
            combine(
                BleLink.state.map { it.connection == ConnectionState.CONNECTED }.distinctUntilChanged(),
                AppSettings.aaStream,
            ) { connected, wanted -> connected && wanted }
                .distinctUntilChanged()
                .collect { run ->
                    wantedRunning = run
                    if (run) {
                        link.start()
                        esp.start()
                    } else {
                        esp.stop()
                        link.stop()
                    }
                }
        }
    }
}
