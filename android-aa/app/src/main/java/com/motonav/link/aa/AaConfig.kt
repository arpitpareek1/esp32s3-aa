// Adapted from REau (AGPL-3.0), app/src/main/java/com/reau/app/aa/AaConfig.kt. Trimmed: no margins, navigation, media or phone channels.
package com.motonav.link.aa

/** The frame Android Auto renders: 800x480, the smallest it has. */
object AaVideo {
    const val WIDTH = 800
    const val HEIGHT = 480
}

/** What this head unit asks of Android Auto; it goes out in the service discovery response and cannot change during a session. */
data class AaConfig(
    /** Dots per inch announced: the higher, the larger Android Auto draws buttons and text. */
    val density: Int = 160,
    /** Announce a touch screen the size of the video. */
    val touch: Boolean = true,
    /**
     * Horizontal margin in pixels (both sides together): Android Auto draws its screen in the middle (800 - marginWidth) x 480 and
     * leaves the rest black. 160 makes the drawn area 640x480, exactly 4:3 like the ESP32's panel.
     */
    val marginWidth: Int = 160,
    val protocolMinor: Int = Messages.MINOR_DEFAULT,
    val versionRequests: Int = VERSION_REQUESTS,
) {
    /** The part of the video the display shows: the whole drawn area. */
    val cropLeft: Int get() = marginWidth / 2
    val cropRight: Int get() = AaVideo.WIDTH - marginWidth / 2

    companion object {
        /** The version request is sent once and the handshake waits its whole budget for the answer (a resend over a socket is only a duplicate). */
        const val VERSION_REQUESTS = 1
    }
}
