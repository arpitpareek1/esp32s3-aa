// Adapted from REau (AGPL-3.0), app/src/main/java/com/reau/app/aa/AapMessageHandlerType.kt. Trimmed: no navigation, media or phone
// channels, no microphone, no audio feed; sound is acknowledged and thrown away.
package com.motonav.link.aa

internal class AapMessageHandlerType(
    private val transport: AapTransport,
    config: AaConfig,
    private val video: (AapMessage) -> Boolean,
) : AapMessageHandler {

    private val aapControl: AapControl = AapControlGateway(transport, config)

    @Throws(AapMessageHandler.HandleException::class)
    @Suppress("TooGenericExceptionCaught")
    override fun handle(message: AapMessage) {
        if (tookMediaData(message)) return
        val msgType = message.type
        if (msgType in 0..31 || msgType in 32768..32799 || msgType in 65504..65535) {
            try {
                aapControl.execute(message)
            } catch (e: Exception) {
                AaLog.e(e)
                throw AapMessageHandler.HandleException(e)
            }
        } else {
            AaLog.e("Unknown msg_type: %d, flags: %d, channel: %d", msgType, message.flags, message.channel)
        }
    }

    /** Media data (types 0 and 1) dealt with and acknowledged: true when [message] was that. */
    private fun tookMediaData(message: AapMessage): Boolean {
        val data = isMediaData(message.type)
        return when {
            message.channel == Channel.ID_VID && video(message) -> {
                if (data) transport.sendMediaAck(message.channel)
                true
            }
            message.isAudio && data -> {
                transport.sendMediaAck(message.channel)
                true
            }
            else -> false
        }
    }

    companion object {
        internal fun isMediaData(type: Int): Boolean = type == 0 || type == 1
    }
}
