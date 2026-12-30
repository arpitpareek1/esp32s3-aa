// Written for MotoNav, after REau's VideoDecoder (AGPL-3.0). Much simpler: one MediaCodec H.264 decoder drawing onto a Surface.
package com.motonav.link.aa

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Decodes Android Auto's H.264 access units onto [surface]. [decode] is called on the read thread. */
internal class AaDecoder(private val surface: Surface?, private val onFirstFrame: () -> Unit, private val encoder: AaFrameEncoder? = null) {
    private var codec: MediaCodec? = null
    @Volatile private var running = false
    private var drain: Thread? = null

    val framesIn = AtomicLong()
    val framesOut = AtomicLong()
    val bytesIn = AtomicLong()
    @Volatile var codecName: String = ""
        private set

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, AaVideo.WIDTH, AaVideo.HEIGHT)
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codecName = c.name
        c.configure(format, surface, null, 0) // no surface: the frames come out as buffers
        c.start()
        codec = c
        running = true
        drain = thread(name = "aa-decoder-out", isDaemon = true) { drainLoop(c) }
    }

    /** False when the unit could not be queued (the codec is behind): the caller asks for a keyframe. */
    fun decode(data: ByteArray, offset: Int, length: Int) {
        val c = codec ?: return
        if (!running) return
        try {
            val index = c.dequeueInputBuffer(INPUT_WAIT_US)
            if (index < 0) {
                AaLog.w("AaDecoder: no input buffer for 20 ms, a unit dropped")
                return
            }
            val buf = c.getInputBuffer(index) ?: return
            buf.clear()
            if (length > buf.capacity()) {
                c.queueInputBuffer(index, 0, 0, 0, 0)
                return
            }
            buf.put(data, offset, length)
            c.queueInputBuffer(index, 0, length, SystemClock.elapsedRealtimeNanos() / 1000, 0)
            framesIn.incrementAndGet()
            bytesIn.addAndGet(length.toLong())
        } catch (e: Exception) {
            AaLog.w("AaDecoder: decode failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var first = true
        while (running) {
            try {
                val index = c.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                if (index >= 0) {
                    if (surface == null) {
                        // Buffer mode: the frame is read here (only when the rate cap wants it), then given back.
                        val enc = encoder
                        if (enc != null && enc.wantsFrame()) c.getOutputImage(index)?.use { enc.submit(it) }
                        c.releaseOutputBuffer(index, false)
                    } else {
                        c.releaseOutputBuffer(index, true)
                    }
                    framesOut.incrementAndGet()
                    if (first) {
                        first = false
                        onFirstFrame()
                    }
                }
            } catch (e: Exception) {
                if (running) AaLog.w("AaDecoder: drain stopped: ${e.javaClass.simpleName}: ${e.message}")
                break
            }
        }
    }

    fun release() {
        running = false
        drain?.join(500)
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }

    private companion object {
        const val INPUT_WAIT_US = 20_000L
        const val OUTPUT_WAIT_US = 20_000L
    }
}
