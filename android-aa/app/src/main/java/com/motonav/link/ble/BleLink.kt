package com.motonav.link.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.motonav.link.Config
import com.motonav.link.log.LogBook
import com.motonav.link.settings.AppSettings
import com.motonav.link.system.SystemState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnectionState(val label: String) {
    DISCONNECTED("Not connected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
}

data class FoundDevice(val address: String, val name: String, val rssi: Int)

data class BleSnapshot(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val bluetoothOn: Boolean = false,
    val scanning: Boolean = false,
    val devices: List<FoundDevice> = emptyList(),
    val targetAddress: String? = null,
    val targetName: String? = null,
    /** Lost the link and trying to get it back (not a fresh user-started connect). */
    val reconnecting: Boolean = false,
    val mtu: Int = 23,
    val error: String? = null,
)

/**
 * Process-wide BLE GATT client for the AA-ESP32. Owned by the process, not the UI,
 * so LinkService keeps the link alive with the activity gone.
 *
 * One GATT operation runs at a time; of each kind of message ("rot", "cal", "ping") only the newest waits.
 * A watchdog pings an idle link and treats an unanswered write as a lost link,
 * so the connection state follows the ESP32 within a few seconds.
 * All state changes happen on the main thread.
 */
@SuppressLint("MissingPermission") // callers check permissions; SecurityException is caught
object BleLink {
    private const val TAG = "BleLink"
    private val PING = "{\"t\":\"ping\"}".toByteArray()

    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(BleSnapshot())
    val state: StateFlow<BleSnapshot> = _state.asStateFlow()

    /** JSON events notified by the ESP32 (see Config.EVENT_CHAR_UUID). */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events

    private var gatt: BluetoothGatt? = null
    private var jsonChar: BluetoothGattCharacteristic? = null
    private var wantConnected = false
    private var reconnectAttempt = 0

    private var writing = false
    private var writeStartedAt = 0L
    private var lastAckAt = 0L

    /** Newest unsent message per kind ("rot", "cal", "ping"). */
    private val latest = LinkedHashMap<String, ByteArray>()

    private val adapter: BluetoothAdapter?
        get() = appContext.getSystemService(BluetoothManager::class.java)?.adapter

    fun init(context: Context) {
        appContext = context.applicationContext
        _state.update { it.copy(bluetoothOn = isBluetoothOn()) }
        ContextCompat.registerReceiver(
            appContext,
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    val on = isBluetoothOn()
                    if (on == _state.value.bluetoothOn) return
                    _state.update { it.copy(bluetoothOn = on) }
                    if (!on) {
                        LogBook.app("[BLE] Bluetooth turned off")
                        stopScan()
                        if (gatt != null) linkLost("Bluetooth turned off")
                    } else {
                        LogBook.app("[BLE] Bluetooth turned on")
                        // Reconnect right away instead of waiting for the back-off timer.
                        if (wantConnected) {
                            main.removeCallbacks(reconnectRunnable)
                            reconnectAttempt = 0
                            openGatt(autoConnect = false)
                        } else if (SystemState.appVisible.value && hasConnectPermission()) { // never starts up unseen
                            reconnectRemembered()
                        }
                    }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun isBluetoothOn(): Boolean = adapter?.isEnabled == true

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.BLUETOOTH_CONNECT) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    // ---- Scanning ----

    private val stopScanRunnable = Runnable { stopScan() }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: safeName(result.device) ?: return
            val found = FoundDevice(result.device.address, name, result.rssi)
            main.post {
                if (_state.value.devices.none { it.address == found.address }) {
                    LogBook.app("[BLE] Found ${found.name} (${found.address}, ${found.rssi} dBm)")
                }
                _state.update { s ->
                    s.copy(devices = s.devices.filterNot { it.address == found.address } + found)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post { _state.update { it.copy(scanning = false, error = "Scan failed (code $errorCode)") } }
        }
    }

    fun startScan() {
        if (_state.value.scanning) return
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) {
            _state.update { it.copy(error = "Bluetooth is off") }
            return
        }
        // Two filters are OR-ed: match the service UUID or the advertised name.
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(Config.SERVICE_UUID)).build(),
            ScanFilter.Builder().setDeviceName(Config.DEVICE_NAME).build(),
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, scanCallback)
        } catch (e: SecurityException) {
            _state.update { it.copy(error = "Bluetooth scan permission missing") }
            return
        } catch (e: RuntimeException) {
            _state.update { it.copy(error = "Bluetooth scan failed: ${e.javaClass.simpleName}") }
            return
        }
        LogBook.app("[BLE] Scanning for ${Config.DEVICE_NAME}")
        _state.update { it.copy(scanning = true, devices = emptyList(), error = null) }
        main.postDelayed(stopScanRunnable, Config.SCAN_DURATION_MS)
    }

    fun stopScan() {
        main.removeCallbacks(stopScanRunnable)
        if (!_state.value.scanning) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
        _state.update { it.copy(scanning = false) }
    }

    // ---- Connection ----

    /** User picked a device: connect now and keep reconnecting until disconnect(). */
    fun connect(device: FoundDevice) {
        stopScan()
        wantConnected = true
        reconnectAttempt = 0
        LogBook.app("[BLE] Connecting to ${device.name} (${device.address})")
        AppSettings.rememberedDevice = device.address to device.name
        _state.update { it.copy(targetAddress = device.address, targetName = device.name, reconnecting = false, error = null) }
        openGatt(autoConnect = false)
    }

    /**
     * Reconnects to the ESP32 used last time, if any (called when the app starts).
     * Caller must hold the Bluetooth permissions.
     */
    fun reconnectRemembered() {
        val (address, name) = AppSettings.rememberedDevice ?: return
        if (_state.value.targetAddress != null || !isBluetoothOn()) return
        LogBook.app("[BLE] Reconnecting to the remembered $name")
        connect(FoundDevice(address, name, 0))
    }

    /** User-initiated: disconnects, or cancels connecting / reconnecting, and forgets the device. */
    fun disconnect() {
        AppSettings.rememberedDevice = null
        if (_state.value.connection != ConnectionState.DISCONNECTED) LogBook.app("[BLE] Disconnect requested")
        drop()
    }

    /** RideCast closes in the background: lets go of the display but remembers it, so opening the app reconnects. */
    fun pause() {
        LogBook.app("[BLE] Paused until the app is opened")
        stopScan()
        drop()
        _state.update { it.copy(targetAddress = null) }
    }

    private fun drop() {
        wantConnected = false
        main.removeCallbacks(reconnectRunnable)
        try {
            gatt?.disconnect()
        } catch (e: RuntimeException) { // SecurityException, or the Bluetooth service died
            Log.w(TAG, "disconnect", e)
        }
        closeGatt()
        _state.update { it.copy(connection = ConnectionState.DISCONNECTED, reconnecting = false) }
    }

    private val reconnectRunnable = Runnable {
        // autoConnect=true lets Android wait for the device without us polling.
        if (wantConnected) openGatt(autoConnect = true)
    }

    private fun scheduleReconnect() {
        if (!isBluetoothOn()) {
            // Nothing to try while Bluetooth is off; turning it on reconnects at once.
            LogBook.app("[BLE] Waiting for Bluetooth to be turned on")
            main.removeCallbacks(reconnectRunnable)
            _state.update { it.copy(connection = ConnectionState.DISCONNECTED, reconnecting = true) }
            return
        }
        val delays = Config.RECONNECT_DELAYS_MS
        val delay = delays[minOf(reconnectAttempt, delays.size - 1)]
        reconnectAttempt++
        LogBook.app("[BLE] Reconnecting in ${delay / 1000} s (attempt $reconnectAttempt)")
        // Shown as "not connected (reconnecting)": the ESP32 is not reachable right now.
        _state.update { it.copy(connection = ConnectionState.DISCONNECTED, reconnecting = true) }
        main.removeCallbacks(reconnectRunnable)
        main.postDelayed(reconnectRunnable, delay)
    }

    private fun openGatt(autoConnect: Boolean) {
        closeGatt()
        val address = _state.value.targetAddress ?: return
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _state.update { it.copy(error = "Bluetooth is off") }
            scheduleReconnect()
            return
        }
        // A background auto-connect may wait for a long time: keep showing "reconnecting".
        if (!autoConnect) _state.update { it.copy(connection = ConnectionState.CONNECTING) }
        try {
            gatt = bt.getRemoteDevice(address)
                .connectGatt(appContext, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            wantConnected = false
            _state.update { it.copy(connection = ConnectionState.DISCONNECTED, error = "Bluetooth connect permission missing") }
        } catch (e: RuntimeException) {
            LogBook.app("[BLE] Connect failed (${e.javaClass.simpleName})")
            gatt = null
            scheduleReconnect()
        }
    }

    private fun closeGatt() {
        main.removeCallbacks(watchdog)
        main.removeCallbacks(setupTimeout)
        try {
            gatt?.close()
        } catch (e: RuntimeException) { // SecurityException, or the Bluetooth service died
            Log.w(TAG, "close", e)
        }
        gatt = null
        jsonChar = null
        writing = false
        latest.clear()
    }

    /** The ESP32 stopped answering (or the stack failed): drop the link and reconnect. */
    private fun linkLost(reason: String) {
        if (gatt == null && _state.value.connection == ConnectionState.DISCONNECTED) return
        LogBook.app("[BLE] Link lost: $reason")
        closeGatt()
        if (wantConnected) scheduleReconnect()
        else _state.update { it.copy(connection = ConnectionState.DISCONNECTED, reconnecting = false) }
    }

    private fun markConnected() {
        lastAckAt = SystemClock.elapsedRealtime()
        LogBook.app("[BLE] Connected to ${_state.value.targetName ?: "ESP32"} (MTU ${_state.value.mtu})")
        _state.update {
            it.copy(
                connection = ConnectionState.CONNECTED, reconnecting = false, error = null,
            )
        }
        main.removeCallbacks(setupTimeout)
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 1_000)
    }

    /**
     * A callback in the setup chain can go missing (seen when the ESP32 reset while the
     * phone was connecting): without this the link would show "Connecting…" forever.
     */
    private val setupTimeout = Runnable {
        if (gatt != null && _state.value.connection == ConnectionState.CONNECTING) {
            linkLost("connection setup took over ${Config.SETUP_TIMEOUT_MS / 1000} s")
        }
    }

    /** Every second while connected: detect a dead link, and ping when idle. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (_state.value.connection != ConnectionState.CONNECTED) return
            val now = SystemClock.elapsedRealtime()
            if (writing && now - writeStartedAt > Config.WRITE_TIMEOUT_MS) {
                linkLost("ESP32 did not answer for ${Config.WRITE_TIMEOUT_MS / 1000} s")
                return
            }
            // Pings keep the on-screen link status live; in the background with nothing
            // being shared they would only cost battery.
            val someoneWatching = SystemState.appVisible.value
            if (someoneWatching && !writing && now - lastAckAt > Config.PING_INTERVAL_MS) {
                sendLatest("ping", PING)
            }
            main.postDelayed(this, 1_000)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g != gatt) return@post
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    reconnectAttempt = 0
                    _state.update { it.copy(connection = ConnectionState.CONNECTING) }
                    main.removeCallbacks(setupTimeout)
                    main.postDelayed(setupTimeout, Config.SETUP_TIMEOUT_MS)
                    try {
                        if (!g.requestMtu(Config.REQUESTED_MTU)) g.discoverServices()
                    } catch (e: RuntimeException) {
                        onStackFailure("MTU request", e)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    linkLost("disconnected (status $status)")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (g != gatt) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) _state.update { it.copy(mtu = mtu) }
                try {
                    g.discoverServices()
                } catch (e: RuntimeException) {
                    onStackFailure("service discovery", e)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (g != gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    // A radio hiccup, not a wrong device: retry instead of forgetting it.
                    linkLost("service discovery failed (status $status)")
                    return@post
                }
                val chr = g.getService(Config.SERVICE_UUID)?.getCharacteristic(Config.LOCATION_CHAR_UUID)
                if (chr == null) {
                    // Wrong device or firmware: retrying would not help.
                    _state.update { it.copy(error = "NAV service not found on device") }
                    disconnect()
                    return@post
                }
                jsonChar = chr
                // Older firmware has no event characteristic: connect without events.
                val events = g.getService(Config.SERVICE_UUID)?.getCharacteristic(Config.EVENT_CHAR_UUID)
                if (events == null || !enableNotifications(g, events)) markConnected()
                // else markConnected() follows in onDescriptorWrite
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (g != gatt || _state.value.connection != ConnectionState.CONNECTING) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) LogBook.app("[BLE] ESP32 events unavailable (status $status)")
                markConnected()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == Config.EVENT_CHAR_UUID) _events.tryEmit(String(value, Charsets.UTF_8))
        }

        @Deprecated("Called instead of the ByteArray version before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onCharacteristicChanged(g, c, c.value ?: return)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (g != gatt) return@post
                writing = false
                lastAckAt = SystemClock.elapsedRealtime()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    LogBook.app("[BLE] Write failed (status $status)")
                    _state.update { it.copy(error = "Write failed (status $status)") }
                }
                pump()
            }
        }
    }

    // ---- Writing ----

    /**
     * Queues a message (write-with-response); only the newest unsent one of each [kind] is kept.
     * Must be called on the main thread. Returns false if not connected.
     */
    fun sendLatest(kind: String, payload: ByteArray): Boolean {
        if (!isReady()) return false
        latest[kind] = payload
        pump()
        return true
    }

    private fun isReady() = _state.value.connection == ConnectionState.CONNECTED && jsonChar != null

    /** Starts the next write if none is in flight. */
    private fun pump() {
        if (writing) return
        val kind = latest.keys.firstOrNull() ?: return
        write(latest.remove(kind)!!)
    }

    private var fastConnection = false

    /** Keeps the short connection interval while the display is in use, so its touches arrive sooner. Costs a little battery. */
    var lowLatency = false
        set(on) {
            field = on
            setFastConnection(on)
        }

    /** High asks for a short connection interval; balanced saves battery. */
    private fun setFastConnection(fast: Boolean) {
        if (fast == fastConnection) return
        fastConnection = fast
        val priority = if (fast) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        try {
            gatt?.requestConnectionPriority(priority)
        } catch (e: RuntimeException) { // SecurityException, or the Bluetooth service died
            Log.w(TAG, "requestConnectionPriority", e)
        }
    }

    /**
     * The Android Bluetooth stack threw instead of returning an error (it restarted
     * or crashed). Posted so the caller finishes before the queue is cleared.
     */
    private fun onStackFailure(operation: String, e: Exception) {
        Log.w(TAG, "Bluetooth stack failure during $operation", e)
        main.post { linkLost("Bluetooth error during $operation (${e.javaClass.simpleName})") }
    }

    private fun write(payload: ByteArray) {
        val g = gatt ?: return
        val c = jsonChar ?: return
        val ok = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                c.value = payload
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        } catch (e: SecurityException) {
            false
        } catch (e: RuntimeException) {
            // e.g. DeadObjectException when the phone's Bluetooth service restarts.
            onStackFailure("write", e)
            false
        }
        if (ok) {
            writing = true
            writeStartedAt = SystemClock.elapsedRealtime()
        } else {
            Log.w(TAG, "writeCharacteristic rejected")
        }
    }

    /** Starts notifications; the descriptor write is answered in onDescriptorWrite. */
    private fun enableNotifications(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        val cccd = c.getDescriptor(Config.CCCD_UUID) ?: return false
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return try {
            if (!g.setCharacteristicNotification(c, true)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, on) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = on
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        } catch (e: SecurityException) {
            false
        } catch (e: RuntimeException) {
            onStackFailure("enable notifications", e)
            false
        }
    }

    private fun safeName(device: BluetoothDevice): String? =
        try { device.name } catch (e: SecurityException) { null }
}
