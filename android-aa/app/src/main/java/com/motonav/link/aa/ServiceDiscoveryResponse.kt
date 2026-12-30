// Rewritten for REau after OpenCfMoto (AGPL-3.0): app/src/main/java/dev/zanderp/opencfmoto/aa/ServiceDiscoveryResponse.kt,
// commit 0abbe2a (itself adapted from headunit-revived, AGPLv3: aap/protocol/messages/ServiceDiscoveryResponse.kt).
// Kept from it: which protobuf messages make up each service, and the two findings in its comments (Android Auto drops
// a head unit that advertises no audio sink; a microphone is required for the connection).
// Changes: the video geometry comes from an AaConfig instead of OpenCfMoto's bike profiles; the touchscreen is never
// advertised; the key list is this app's; the identity strings are this app's.
package com.motonav.link.aa

import com.motonav.link.aa.proto.Common
import com.motonav.link.aa.proto.Control
import com.motonav.link.aa.proto.Media
import com.motonav.link.aa.proto.Sensors

/**
 * What this head unit tells Android Auto it has. It decides
 * how Android Auto behaves for the whole session:
 *
 * - **Sensors**: driving status ("unrestricted" keeps the full screen) and night (switches the map's theme).
 * - **Video**: H.264 Baseline at 30 frames a second, 800×480 ([AaVideo]), with the density and margins of [AaConfig].
 * - **Input**: keys and the rotary wheel, and NO touchscreen: the dash has none, and advertising the wheel is what
 *   makes Android Auto draw a focus that keys can move.
 * - **System audio sink**: Android Auto drops a head unit that advertises no audio sink right after discovery. The
 *   sound it sends there is acknowledged and thrown away.
 * - **Microphone**: required for the connection. Advertised, never opened (AapControlMedia answers a request).
 *
 * Not advertised, on purpose: the media and speech audio sinks. Advertising those is what takes the navigation
 * voice off the phone's own output and sends it down this protocol; without them Waze keeps talking through the
 * phone, to the rider's headset.
 */
class ServiceDiscoveryResponse(config: AaConfig) :
    AapMessage(Channel.ID_CTR, Control.ControlMsgType.MESSAGE_SERVICE_DISCOVERY_RESPONSE_VALUE, makeProto(config)) {

    companion object {
        /**
         * The channels that the response for [config] announces: the control channel (always open) and the id of each service in it, read from the same message
         * that [makeProto] builds, so what is announced and what a request to open a channel accepts ([ChannelOpen]) never differ.
         */
        fun announcedChannels(config: AaConfig): Set<Int> = setOf(Channel.ID_CTR) + makeProto(config).servicesList.map { it.id }

        /** KEYCODE values of android.view.KeyEvent, and the rotary wheel's own code. */
        const val KEY_SCROLL_WHEEL = 65536
        const val KEY_UP = 19
        const val KEY_DOWN = 20
        const val KEY_LEFT = 21
        const val KEY_RIGHT = 22
        const val KEY_ENTER = 23
        const val KEY_MEDIA_NEXT = 87
        const val KEY_MEDIA_PREVIOUS = 88
        const val KEY_MEDIA_PLAY_PAUSE = 85
        const val KEY_BACK = 4
        const val KEY_HOME = 3
        const val KEY_ASSISTANT = 84
        const val KEY_CALL = 5
        const val KEY_ENDCALL = 6

        /** The head unit's own NAVIGATION button of Android Auto (0x10002, not an Android keycode): it opens the last navigation app used, full screen, from any screen. */
        const val KEY_NAVIGATION = 65538

        /** The head unit's own MEDIA button of Android Auto (0x10001): it opens the last media app used (proved on the DHU, 17/11/2026: Spotify). */
        const val KEY_MEDIA = 65537

        /** The head unit's own PHONE button of Android Auto (0x10004): it opens the phone. */
        const val KEY_TEL = 65540

        /** The keys declared to Android Auto: the wheel, the four arrows, confirm, back, and (for the dash's
         *  joystick) home and assistant, as OpenCfMoto declares them: without home the joystick cannot reach the app list.
         *  Next and previous song and play/pause, for the actions of the joystick's page. The car's phone keys, call
         *  and end call, for the joystick's answer and end (AaCallKeys). The navigation button, for the joystick's "open the navigation". The media and
         *  phone buttons, for the joystick's "open the music app" and "open the phone". */
        val SUPPORTED_KEYCODES = listOf(KEY_SCROLL_WHEEL, KEY_UP, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_ENTER, KEY_BACK, KEY_HOME, KEY_ASSISTANT,
            KEY_MEDIA_NEXT, KEY_MEDIA_PREVIOUS, KEY_MEDIA_PLAY_PAUSE, KEY_CALL, KEY_ENDCALL, KEY_NAVIGATION, KEY_MEDIA, KEY_TEL)

        private const val MAKE = "MotoNav"
        private const val MODEL = "MotoNav"
        private const val YEAR = "2026"
        private const val VEHICLE_ID = "motonav"
        private const val SOFTWARE_BUILD = "1"

        private const val SOFTWARE_VERSION = "0.1"

        private fun makeProto(config: AaConfig): Control.ServiceDiscoveryResponse = Control.ServiceDiscoveryResponse.newBuilder().apply {
            make = MAKE
            model = MODEL
            year = YEAR
            vehicleId = VEHICLE_ID
            headUnitMake = MAKE
            headUnitModel = MODEL
            headUnitSoftwareBuild = SOFTWARE_BUILD
            headUnitSoftwareVersion = SOFTWARE_VERSION
            driverPosition = Control.DriverPosition.DRIVER_POSITION_LEFT
            canPlayNativeMediaDuringVr = false
            hideProjectedClock = false
            displayName = MAKE
            headunitInfo = carHeadUnitInfo()
            addServices(sensors())
            addServices(video(config))
            addServices(input(config))
            addServices(AudioServices.systemAudio())
            addServices(AudioServices.microphone())
        }.build()

        /** The head unit info as it has always gone out, with this app's own field numbers ([Common.HeadUnitInfo]); off, the bytes are these. */
        private fun carHeadUnitInfo(): Common.HeadUnitInfo = Common.HeadUnitInfo.newBuilder().apply {
            headUnitMake = MAKE
            headUnitModel = MODEL
            make = MAKE
            model = MODEL
            year = YEAR
            vehicleId = VEHICLE_ID
            headUnitSoftwareBuild = SOFTWARE_BUILD
            headUnitSoftwareVersion = SOFTWARE_VERSION
        }.build()

        private fun sensors(): Control.Service = Control.Service.newBuilder().apply {
            id = Channel.ID_SEN
            sensorSourceService = Control.Service.SensorSourceService.newBuilder().apply {
                for (type in listOf(Sensors.SensorType.DRIVING_STATUS, Sensors.SensorType.NIGHT)) {
                    addSensors(Control.Service.SensorSourceService.Sensor.newBuilder().setType(type))
                }
            }.build()
        }.build()

        private fun video(config: AaConfig): Control.Service = Control.Service.newBuilder().apply {
            id = Channel.ID_VID
            mediaSinkService = Control.Service.MediaSinkService.newBuilder().apply {
                availableType = Media.MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP
                audioType = Media.AudioStreamType.NONE
                availableWhileInCall = true
                addVideoConfigs(
                    Control.Service.MediaSinkService.VideoConfiguration.newBuilder().apply {
                        codecResolution = Control.Service.MediaSinkService.VideoConfiguration.VideoCodecResolutionType._800x480
                        frameRate = Control.Service.MediaSinkService.VideoConfiguration.VideoFrameRateType._30
                        density = config.density
                        marginWidth = config.marginWidth
                        marginHeight = 0
                        videoCodecType = Media.MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP
                    },
                )
            }.build()
        }.build()

        /** The keys and the wheel; with [AaConfig.touch], also a touch screen the size of the video (off: bytes as before). */
        private fun input(config: AaConfig): Control.Service = Control.Service.newBuilder().apply {
            id = Channel.ID_INP
            inputSourceService = Control.Service.InputSourceService.newBuilder().addAllKeycodesSupported(SUPPORTED_KEYCODES).apply {
                if (config.touch) {
                    touchscreen = Control.Service.InputSourceService.TouchConfig.newBuilder()
                        .setWidth(AaVideo.WIDTH).setHeight(AaVideo.HEIGHT).build()
                }
            }.build()
        }.build()
    }
}

/** The sound services announced to Android Auto: the system sink and the microphone. */
private object AudioServices {
    private const val AUDIO_SAMPLE_RATE = 16_000
    private const val AUDIO_BITS = 16

    fun systemAudio(): Control.Service = Control.Service.newBuilder().apply {
        id = Channel.ID_AU2
        mediaSinkService = Control.Service.MediaSinkService.newBuilder().apply {
            availableType = Media.MediaCodecType.MEDIA_CODEC_AUDIO_PCM
            audioType = Media.AudioStreamType.SYSTEM
            addAudioConfigs(pcmMono())
        }.build()
    }.build()

    fun microphone(): Control.Service = Control.Service.newBuilder().apply {
        id = Channel.ID_MIC
        mediaSourceService = Control.Service.MediaSourceService.newBuilder().apply {
            type = Media.MediaCodecType.MEDIA_CODEC_AUDIO_PCM
            audioConfig = pcmMono()
        }.build()
    }.build()

    fun pcmMono(): Media.AudioConfiguration = pcm(AUDIO_SAMPLE_RATE, 1)

    fun pcm(rate: Int, channels: Int): Media.AudioConfiguration = Media.AudioConfiguration.newBuilder().apply {
        sampleRate = rate
        numberOfBits = AUDIO_BITS
        numberOfChannels = channels
    }.build()
}
