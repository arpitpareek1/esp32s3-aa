package com.motonav.link

import android.app.Application
import com.motonav.link.aa.AaSession
import com.motonav.link.ble.BleLink
import com.motonav.link.ble.ConnectionState
import com.motonav.link.ble.LinkService
import com.motonav.link.settings.AppSettings
import com.motonav.link.system.SystemState
import com.motonav.link.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

class NavApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.init(this)
        BleLink.init(this)
        AaSession.init(this)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // Debug builds only: `adb shell am broadcast -a com.motonav.aa.DEBUG_AA --es a rot_next -p com.motonav.aa`
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                    intent?.getStringExtra("a")?.let { AaSession.link.sendControl(it) }
                    // where to look for releases, for testing updates
                    intent?.getStringExtra("releases")?.let { Updater.releasesUrl = it; Updater.check() }
                    // "quality:fps:sharpen:brightness", for measuring picture settings
                    intent?.getStringExtra("tune")?.split(":")?.map { it.toInt() }?.let { (q, f, sh, b) -> AppSettings.setTune(AppSettings.Tune(q, f, sh, b)) }
                }
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this, receiver, android.content.IntentFilter("com.motonav.aa.DEBUG_AA"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            // From the first attempt to connect, so the notification is there whenever the app works in the background.
            BleLink.state.map { it.targetAddress to it.connection }.distinctUntilChanged().collect { (target, _) ->
                if (target != null && SystemState.appVisible.value) LinkService.start(this@NavApp)
            }
        }
        scope.launch {
            // The display remembers its rotation; this keeps it in step with the switch (retrying while the link finishes setting up).
            kotlinx.coroutines.flow.combine(BleLink.state.map { it.connection }.distinctUntilChanged(), com.motonav.link.settings.AppSettings.flip) { c, f -> c to f }
                .collectLatest { (c, f) ->
                    if (c != ConnectionState.CONNECTED) return@collectLatest
                    val msg = "{\"t\":\"rot\",\"v\":${if (f) 1 else 0}}".toByteArray()
                    repeat(8) {
                        if (BleLink.sendLatest("rot", msg)) return@collectLatest
                        kotlinx.coroutines.delay(1000)
                    }
                }
        }
        scope.launch {
            // The display's firmware version; displays from before 1.1.0 do not answer.
            BleLink.state.map { it.connection == ConnectionState.CONNECTED }.distinctUntilChanged().collectLatest { connected ->
                Updater.setBoardVersion(null)
                if (connected) repeat(4) {
                    if (Updater.state.value.board != null) return@collectLatest
                    BleLink.sendLatest("ver", "{\"t\":\"ver\"}".toByteArray())
                    kotlinx.coroutines.delay(1500)
                }
            }
        }
        scope.launch {
            BleLink.events.collect { json ->
                val event = try { JSONObject(json) } catch (e: JSONException) { return@collect }
                when (event.optString("t")) {
                    "aa" -> AaSession.link.sendControl(event.optString("a"))
                    "ver" -> Updater.setBoardVersion(event.optString("v").takeIf { it.isNotEmpty() })
                }
            }
        }
    }
}
