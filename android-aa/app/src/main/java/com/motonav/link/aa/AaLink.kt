// Written for MotoNav, after REau's AaReceiver (AGPL-3.0), which in turn follows OpenCfMoto and headunit-revived (AGPL-3.0).
// Dials Android Auto's developer head-unit server on 127.0.0.1:5277 (Android Auto 17.4 and newer), runs one session at a
// time and decodes its video onto a Surface.
package com.motonav.link.aa

import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AaState { IDLE, SERVER_OFF, CONNECTING, ACTIVE }

/** What the debug screen shows. */
data class AaStatus(
    val state: AaState = AaState.IDLE,
    val fps: Int = 0,
    val unitsIn: Long = 0,
    val framesOut: Long = 0,
    val kbPerSec: Int = 0,
    val decoder: String = "",
    val jpeg: JpegStats = JpegStats(),
    val note: String = "",
    /** Handshakes in a row that Android Auto never answered (an old Android Auto does this). */
    val handshakeFailures: Int = 0,
)

class AaLink(private val context: Context, config: AaConfig = AaConfig(), private val onJpeg: (ByteArray) -> Unit = {}) {
    /** What the next session announces (density etc.); a running session keeps the one it started with. */
    @Volatile var config: AaConfig = config

    /** Day/night reported to Android Auto, so its maps follow the app's light/dark choice. */
    @Volatile private var night = false
    fun setNight(isNight: Boolean) {
        night = isNight
        transport?.sendNightMode(isNight)
    }

    private val _status = MutableStateFlow(AaStatus())
    val status: StateFlow<AaStatus> = _status

    @Volatile private var running = false
    @Volatile private var transport: AapTransport? = null
    @Volatile private var socket: Socket? = null
    private var worker: Thread? = null

    /** Set from the test screen; picked up by the next frame. */
    @Volatile var jpegQuality: Int = 88
        set(v) { field = v; encoder?.quality = v; encoder?.reencode() }
    @Volatile var jpegMaxFps: Int = 15
        set(v) { field = v; encoder?.maxFps = v }
    @Volatile var jpegSharpen: Int = 5
        set(v) { field = v; encoder?.sharpen = v; encoder?.reencode() }
    @Volatile var jpegBrightness: Int = 0
        set(v) { field = v; encoder?.brightness = v; encoder?.reencode() }
    @Volatile private var encoder: AaFrameEncoder? = null

    fun start() {
        if (running) return
        running = true
        ConscryptInitializer.initialize()
        worker = thread(name = "aa-link", isDaemon = true) { loop() }
    }

    /** An ESP32 control: "rot_prev", "rot_next", "enter", "back" or "home". Ignored unless a session is open. */
    fun sendControl(action: String) {
        val t = transport ?: return
        if (_status.value.state != AaState.ACTIVE) return
        if (action.length > 3 && action[2] == ':' && action[0] == 't' && action[1] in "dmu") { // "td:x:y" / "tm:" / "tu:": a finger on the display, 320x240
            val (x, y) = action.substring(3).split(":").map { it.toInt() }
            // Android Auto's touch space is the drawn area (marginWidth narrower than the video), which the ESP32's picture shows whole.
            val vx = (x * (AaVideo.WIDTH - config.marginWidth) / 320).coerceIn(0, AaVideo.WIDTH - config.marginWidth - 1)
            val vy = (y * AaVideo.HEIGHT / 240).coerceIn(0, AaVideo.HEIGHT - 1)
            t.send(TouchReport(when (action[1]) { 'd' -> 0; 'u' -> 1; else -> 2 }, vx, vy))
            return
        }
        if (action.startsWith("swipe:")) { // debug: "swipe:x1:y1:x2:y2:ms" in video pixels, 16 ms steps
            val (x1, y1, x2, y2, ms) = action.removePrefix("swipe:").split(":").map { it.toInt() }
            Thread {
                val n = (ms / 16).coerceAtLeast(2)
                t.send(TouchReport(0, x1, y1))
                for (i in 1..n) { Thread.sleep(16); t.send(TouchReport(2, x1 + (x2 - x1) * i / n, y1 + (y2 - y1) * i / n)) }
                t.send(TouchReport(1, x2, y2))
            }.start()
            return
        }
        if (action.startsWith("tap:")) { // "tap:x:y" in 800x480 video pixels (debug and touch tests)
            val (x, y) = action.removePrefix("tap:").split(":").map { it.toInt() }
            AaLog.i("AaLink: touch $x,$y")
            t.send(TouchReport(0, x, y)); Thread.sleep(120); t.send(TouchReport(1, x, y))
            return
        }
        if (action.startsWith("key:")) { pressKey(t, action.removePrefix("key:").toInt()); return } // debug: any supported keycode
        when (action) {
            "rot_prev" -> t.send(RotaryReport(-1))
            "rot_next" -> t.send(RotaryReport(1))
            "enter" -> pressKey(t, ServiceDiscoveryResponse.KEY_ENTER)
            "back" -> pressKey(t, ServiceDiscoveryResponse.KEY_BACK)
            "home" -> pressKey(t, ServiceDiscoveryResponse.KEY_HOME)
            // Android Auto draws its bar (apps, mic, grid) along the bottom at the Small size and down the right side at the others.
            "bar" -> pressKey(t, if (config.density <= 160) ServiceDiscoveryResponse.KEY_DOWN else ServiceDiscoveryResponse.KEY_RIGHT)
            "content" -> pressKey(t, if (config.density <= 160) ServiceDiscoveryResponse.KEY_UP else ServiceDiscoveryResponse.KEY_LEFT)
            // The display's button: one press goes to the next app (Maps, Music, Phone), or always to Maps when that setting is off.
            "maps" -> if (com.motonav.link.settings.AppSettings.oneButton.value) pressKey(t, nextApp()) else pressKey(t, ServiceDiscoveryResponse.KEY_NAVIGATION)
            "nav" -> { appIndex = 0; pressKey(t, ServiceDiscoveryResponse.KEY_NAVIGATION) } // the car's navigation button: opens the map from anywhere
            "music" -> { appIndex = 1; pressKey(t, ServiceDiscoveryResponse.KEY_MEDIA) }
            "phone" -> { appIndex = 2; pressKey(t, ServiceDiscoveryResponse.KEY_TEL) }
        }
    }

    private var appIndex = 2 // the app last opened by the button: 0 Maps, 1 Music, 2 Phone (so the first press opens Maps)
    private fun nextApp(): Int {
        appIndex = (appIndex + 1) % 3
        return intArrayOf(ServiceDiscoveryResponse.KEY_NAVIGATION, ServiceDiscoveryResponse.KEY_MEDIA, ServiceDiscoveryResponse.KEY_TEL)[appIndex]
    }

    private fun pressKey(t: AapTransport, keycode: Int) {
        t.send(KeyReport(keycode, true))
        t.send(KeyReport(keycode, false))
    }

    fun stop() {
        running = false
        runCatching { transport?.stop() }
        runCatching { socket?.close() }
        worker?.interrupt()
        _status.value = AaStatus(AaState.IDLE)
    }

    private fun set(state: AaState, note: String = "") {
        if (_status.value.state != state) AaLog.i("AaLink: $state $note")
        _status.value = _status.value.copy(state = state, note = note)
    }

    private fun loop() {
        while (running) {
            val s = Socket()
            socket = s
            try {
                set(AaState.CONNECTING, "dialling 127.0.0.1:$PORT")
                s.connect(InetSocketAddress("127.0.0.1", PORT), DIAL_TIMEOUT_MS)
            } catch (e: Exception) {
                runCatching { s.close() }
                set(AaState.SERVER_OFF, "Nothing on port $PORT. In Android Auto's developer settings, start the head unit server.")
                sleep(REDIAL_MS)
                continue
            }
            try {
                session(s)
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                AaLog.e("AaLink: session failed", e)
                set(AaState.CONNECTING, "session failed: ${e.message}")
            } finally {
                runCatching { s.close() }
                transport = null
            }
            sleep(AFTER_DROP_MS)
        }
    }

    private fun session(s: Socket) {
        val link = SocketAccessoryConnection(s)
        val t = AapTransport(context, protocolMinor = config.protocolMinor, versionRequests = config.versionRequests)
        transport = t
        t.nightMode = night
        val enc = AaFrameEncoder(config.cropLeft, config.cropRight, onJpeg, config.density).also { it.quality = jpegQuality; it.maxFps = jpegMaxFps; it.sharpen = jpegSharpen; it.brightness = jpegBrightness }
        encoder = enc
        val decoder = AaDecoder(enc.surface, { AaLog.i("AaLink: first picture") }, enc)
        decoder.start()
        val ended = java.util.concurrent.CountDownLatch(1)
        t.onQuit = { clean ->
            AaLog.i("AaLink: session over (clean=$clean)")
            ended.countDown()
        }
        var video: AapVideo? = null
        try {
            set(AaState.CONNECTING, "handshake")
            if (!t.startHandshake(link)) {
                set(AaState.CONNECTING, "handshake failed")
                _status.value = _status.value.copy(handshakeFailures = _status.value.handshakeFailures + 1)
                return
            }
            video = AapVideo(
                decode = { buf, off, len -> decoder.decode(buf, off, len) },
                onFrameCorrupted = { t.triggerFocusCycleRecovery() },
            )
            val v = video
            t.startReading(AapMessageHandlerType(t, config) { v.process(it) })
            set(AaState.ACTIVE, "session open")
            _status.value = _status.value.copy(handshakeFailures = 0)
            var lastOut = 0L
            var lastBytes = 0L
            while (running && !ended.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
                val out = decoder.framesOut.get()
                val bytes = decoder.bytesIn.get()
                _status.value = _status.value.copy(
                    fps = (out - lastOut).toInt(), unitsIn = decoder.framesIn.get(), framesOut = out,
                    kbPerSec = ((bytes - lastBytes) / 1024).toInt(), decoder = decoder.codecName, jpeg = enc.takeStats(),
                )
                _status.value.jpeg.let { j -> android.util.Log.i("TUNE", "q=$jpegQuality sh=$jpegSharpen br=$jpegBrightness cap=$jpegMaxFps sent=${j.fps}/s kb=${j.avgBytes / 1024.0} enc=${j.encodeMs}ms") }
                lastOut = out
                lastBytes = bytes
            }
        } finally {
            video?.release()
            runCatching { t.quit() }
            decoder.release()
            encoder = null
            enc.release()
        }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    companion object {
        const val PORT = 5277
        private const val DIAL_TIMEOUT_MS = 800
        private const val REDIAL_MS = 2_000L
        private const val AFTER_DROP_MS = 1_000L
    }
}
