package com.motonav.link

import java.util.UUID

/** Shared settings. BLE values must match firmware/aa_esp32/config.h. */
object Config {
    const val APP_VERSION = "1.0.0"
    const val DEVICE_NAME = "AA-ESP32"
    // Different UUIDs from the classic MotoNav firmware, so the two never see each other's ESP32.
    val SERVICE_UUID: UUID = UUID.fromString("7b2e1001-8d6a-4c3b-a921-5f0e7a2d1000")
    /** Write: JSON messages (only ping now). */
    val LOCATION_CHAR_UUID: UUID = UUID.fromString("7b2e1002-8d6a-4c3b-a921-5f0e7a2d1000")
    /** Notify: JSON events from the ESP32 ({"t":"aa","a":"rot_next"}). */
    val EVENT_CHAR_UUID: UUID = UUID.fromString("7b2e1005-8d6a-4c3b-a921-5f0e7a2d1000")
    /** Standard descriptor that switches notifications on. */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val REQUESTED_MTU = 247
    const val SCAN_DURATION_MS = 10_000L
    const val SETUP_TIMEOUT_MS = 10_000L
    const val WRITE_TIMEOUT_MS = 5_000L
    const val PING_INTERVAL_MS = 3_000L
    val RECONNECT_DELAYS_MS = longArrayOf(2_000, 5_000, 10_000, 30_000)
}
