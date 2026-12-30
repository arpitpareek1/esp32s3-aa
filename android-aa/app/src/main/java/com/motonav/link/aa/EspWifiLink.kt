// Written for MotoNav. Joins the ESP32's own Wi-Fi network (firmware/aa_esp32/config.h) and sends it JPEG frames, or a firmware update, over TCP.
package com.motonav.link.aa

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class EspLinkState { OFF, JOINING, CONNECTED, FAILED }

data class EspLinkStatus(val state: EspLinkState = EspLinkState.OFF, val note: String = "", val sentFrames: Long = 0, val sentKb: Long = 0)

/**
 * Asks Android to join the ESP32's network (the system shows its own "connect to ..." prompt the first time),
 * then keeps a TCP connection to it. [send] writes one frame: 4-byte little-endian length, then the JPEG.
 * The phone's other traffic is untouched: only this socket is bound to the ESP32's network.
 */
class EspWifiLink(context: Context) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val _status = MutableStateFlow(EspLinkStatus())
    val status: StateFlow<EspLinkStatus> = _status

    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var out: BufferedOutputStream? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var network: Network? = null
    private var frames = 0L
    private var bytes = 0L
    private val header = ByteArray(4)
    @Volatile private var last: ByteArray? = null
    @Volatile private var lastSentAt = 0L
    /** A firmware update has the network to itself. */
    @Volatile private var paused = false

    /**
     * Android Auto sends a new picture only when the screen changes, and the ESP32 drops the link after 3 s of silence (and
     * leaves its Android Auto page after 2 s): while the screen is still, the last picture is sent again twice a second.
     */
    private fun startRepeater() = thread(name = "esp-repeat", isDaemon = true) {
        while (callback != null) {
            Thread.sleep(250)
            val j = last ?: continue
            if (out != null && android.os.SystemClock.elapsedRealtime() - lastSentAt >= 500) send(j)
        }
    }

    fun start() {
        if (callback != null) {
            if (_status.value.state != EspLinkState.FAILED) return
            stop() // a failed attempt leaves its callback registered; clear it so Retry works
        }
        _status.value = EspLinkStatus(EspLinkState.JOINING, "asking Android to join $SSID")
        val specifier = WifiNetworkSpecifier.Builder().setSsid(SSID).setWpa2Passphrase(PASSWORD).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                network = n
                thread(name = "esp-connect", isDaemon = true) { connect(n) }
            }
            override fun onLost(n: Network) {
                closeSocket()
                _status.value = EspLinkStatus(EspLinkState.JOINING, "Wi-Fi lost, waiting")
            }
            override fun onUnavailable() {
                _status.value = EspLinkStatus(EspLinkState.FAILED, "could not join $SSID (declined or out of range)")
                callback = null
            }
        }
        callback = cb
        cm.requestNetwork(request, cb, JOIN_TIMEOUT_MS)
        startRepeater()
    }

    private fun connect(n: Network) {
        if (network !== n || callback == null) return
        _status.value = EspLinkStatus(EspLinkState.JOINING, "joined, connecting to $HOST:$PORT")
        repeat(8) { attempt ->
            if (network !== n || callback == null) return // stopped meanwhile
            try {
                val s = n.socketFactory.createSocket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(HOST, PORT), 2000)
                socket = s
                out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                frames = 0; bytes = 0
                _status.value = EspLinkStatus(EspLinkState.CONNECTED, "streaming to the ESP32")
                return
            } catch (e: IOException) {
                AaLog.w("EspWifiLink: connect try ${attempt + 1}: ${e.message}")
                Thread.sleep(800)
            }
        }
        // Keep trying while this attempt is still wanted (the ESP32 may be rebooting).
        if (network === n && callback != null) {
            _status.value = EspLinkStatus(EspLinkState.JOINING, "joined, waiting for the ESP32 at $HOST:$PORT")
            Thread.sleep(3000)
            if (network === n && callback != null) connect(n)
        }
    }

    /** One frame; called on the encoder thread. Frames are dropped while there is no connection. */
    @Synchronized
    fun send(jpeg: ByteArray) {
        if (paused) return
        last = jpeg
        lastSentAt = android.os.SystemClock.elapsedRealtime()
        val o = out ?: return
        try {
            val n = jpeg.size
            header[0] = n.toByte(); header[1] = (n shr 8).toByte(); header[2] = (n shr 16).toByte(); header[3] = (n shr 24).toByte()
            o.write(header)
            o.write(jpeg)
            o.flush()
            frames++
            bytes += n + 4
            if (frames % 10 == 0L) _status.value = _status.value.copy(sentFrames = frames, sentKb = bytes / 1024)
        } catch (e: IOException) {
            AaLog.w("EspWifiLink: send failed: ${e.message}")
            closeSocket()
            if (callback == null) return // stopped, not lost
            _status.value = EspLinkStatus(EspLinkState.JOINING, "connection lost, reconnecting")
            network?.let { n -> thread(name = "esp-reconnect", isDaemon = true) { Thread.sleep(500); connect(n) } }
        }
    }

    /** Sends a firmware [image] with its [signature] to the display (firmware/aa_esp32/aa_ota.h). Blocks; throws with a reason for the user. */
    fun sendFirmware(image: ByteArray, signature: ByteArray, onProgress: (Float) -> Unit) {
        paused = true
        val startedHere = callback == null
        if (startedHere) start()
        try {
            val until = android.os.SystemClock.elapsedRealtime() + JOIN_TIMEOUT_MS
            while (network == null) {
                if (callback == null || android.os.SystemClock.elapsedRealtime() > until) throw IOException("The phone could not join the display's Wi-Fi.")
                Thread.sleep(200)
            }
            val answer = try {
                network!!.socketFactory.createSocket().use { s ->
                    s.connect(InetSocketAddress(HOST, OTA_PORT), 5000)
                    s.soTimeout = 30_000
                    val o = s.getOutputStream()
                    val size = image.size
                    o.write("RCOTA1".toByteArray())
                    o.write(byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte(), signature.size.toByte(), (signature.size shr 8).toByte()))
                    o.write(signature)
                    var done = 0
                    while (done < size) {
                        val n = minOf(8192, size - done)
                        o.write(image, done, n)
                        done += n
                        onProgress(done.toFloat() / size)
                    }
                    o.flush()
                    s.getInputStream().bufferedReader().readLine()
                }
            } catch (e: IOException) {
                AaLog.w("EspWifiLink: firmware: $e")
                throw IOException("The connection to the display was lost. It keeps its old firmware; try again.")
            }
            if (answer != "OK") throw IOException("The display refused the update: ${answer?.removePrefix("ERR ") ?: "no answer"}.")
        } finally {
            paused = false
            if (startedHere) stop()
        }
    }

    private fun closeSocket() {
        out = null
        runCatching { socket?.close() }
        socket = null
    }

    fun stop() {
        val registered = callback
        callback = null // first, so the sending and connecting threads see a stop and not a lost connection
        network = null
        closeSocket()
        registered?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        _status.value = EspLinkStatus()
    }

    companion object {
        const val SSID = "MotoNav-AA"
        const val PASSWORD = "motonav-aa"
        const val HOST = "192.168.4.1"
        const val PORT = 5278
        private const val OTA_PORT = 5279
        private const val JOIN_TIMEOUT_MS = 60_000
    }
}
