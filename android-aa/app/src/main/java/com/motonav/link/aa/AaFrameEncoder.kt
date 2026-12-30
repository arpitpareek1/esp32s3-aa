// Written for MotoNav. Takes decoded Android Auto frames (800x480 RGBA) and turns them into small JPEGs for the ESP32 display.
package com.motonav.link.aa

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What the encoder has done, for the test screen. */
data class JpegStats(val fps: Int = 0, val avgBytes: Int = 0, val encodeMs: Int = 0)

/**
 * The decoder's [surface] feeds an [ImageReader]; each frame is cropped to the 4:3 centre ([cropLeft]..[cropRight]),
 * scaled to [OUT_W]x[OUT_H] and compressed to JPEG at [quality]. At most [maxFps] a second; [onJpeg] gets each one, on the encoder thread.
 */
internal class AaFrameEncoder(
    private val cropLeft: Int,
    private val cropRight: Int,
    private val onJpeg: (ByteArray) -> Unit,
    density: Int = 160,
) {
    @Volatile var quality = 88
    @Volatile var maxFps = 15
    /** Sharpening in eighths (0 = off). */
    @Volatile var sharpen = SHARPEN
    /** Brightness lift in tenths of a gamma step (0 = none, 10 = gamma 2.0): lightens the darks without clipping the whites. */
    @Volatile var brightness = 0

    private val thread = HandlerThread("aa-jpeg").apply { start() }
    /** Some phones cannot give the decoder's frames to an ImageReader (see AppSettings.decodeToBuffers): then [submit] gets them from the codec. */
    val bufferMode = com.motonav.link.settings.AppSettings.decodeToBuffers
    private val reader: ImageReader? =
        if (bufferMode) null else ImageReader.newInstance(AaVideo.WIDTH, AaVideo.HEIGHT, ImageFormat.YUV_420_888, 3)
    val surface: Surface? get() = reader?.surface

    private val small = Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(OUT_W * OUT_H)
    private val out = ByteArrayOutputStream(32 * 1024)

    private var lastEncodeAt = 0L
    private var loggedFirst = false
    private val produced = AtomicInteger()
    private val bytes = AtomicLong()
    private val encodeNs = AtomicLong()
    private var lastCount = 0
    private var lastBytes = 0L
    private var lastNs = 0L

    init {
        reader?.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { image -> try { handle(image) } finally { image.close() } } }, Handler(thread.looper))
    }

    private val planes = arrayOfNulls<ByteArray>(3)

    /** One bulk copy of a plane into a reused array (reading the buffer byte by byte was 50 times slower). */
    private fun copyPlane(buf: java.nio.ByteBuffer, index: Int): ByteArray {
        val n = buf.remaining()
        var a = planes[index]
        if (a == null || a.size < n) { a = ByteArray(n); planes[index] = a }
        buf.get(a, 0, n)
        return a
    }

    /** Crops, shrinks and converts a YUV frame straight into [small] (BT.601, limited range; each output pixel is a 2x2 average of luma). */
    private fun convert(image: android.media.Image) {
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val t0 = System.nanoTime()
        val yB = copyPlane(yP.buffer, 0)
        val uB = copyPlane(uP.buffer, 1)
        val vB = copyPlane(vP.buffer, 2)
        val tCopy = System.nanoTime()
        val yStride = yP.rowStride
        val cStride = uP.rowStride
        val cPix = uP.pixelStride
        val w = image.width
        val h = image.height
        val sx = (cropRight - cropLeft).toFloat() / OUT_W
        val sy = h.toFloat() / OUT_H
        for (oy in 0 until OUT_H) {
            val y0 = minOf((oy * sy).toInt(), h - 2)
            for (ox in 0 until OUT_W) {
                val x0 = minOf(cropLeft + (ox * sx).toInt(), w - 2)
                val yy = (yB[y0 * yStride + x0].toInt() and 0xFF) + (yB[y0 * yStride + x0 + 1].toInt() and 0xFF) +
                    (yB[(y0 + 1) * yStride + x0].toInt() and 0xFF) + (yB[(y0 + 1) * yStride + x0 + 1].toInt() and 0xFF)
                val ci = (y0 shr 1) * cStride + (x0 shr 1) * cPix
                val u = (uB[ci].toInt() and 0xFF) - 128
                val v = (vB[ci].toInt() and 0xFF) - 128
                val c = (yy / 4 - 16) * 298
                val r = ((c + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((c - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((c + 516 * u + 128) shr 8).coerceIn(0, 255)
                pixels[oy * OUT_W + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        sharpen()
        small.setPixels(sharp, 0, OUT_W, 0, 0, OUT_W, OUT_H)
        copyNs += tCopy - t0; convNs += System.nanoTime() - tCopy
    }
    private val sharp = IntArray(OUT_W * OUT_H)
    private var yuvVerified = false



    /** A light sharpen (the pixel plus half its difference from the average of its four neighbours): shrinking 2:1 softens text and thin lines. */
    private val lut = IntArray(256) { it }
    private var lutFor = 0

    private fun sharpen() {
        val sharpen = this.sharpen
        val b = brightness
        if (b != lutFor) {
            lutFor = b
            val inv = 1.0 / (1.0 + b / 10.0)
            for (i in 0..255) lut[i] = (255.0 * Math.pow(i / 255.0, inv) + 0.5).toInt().coerceIn(0, 255)
        }
        for (y in 0 until OUT_H) {
            val up = if (y > 0) y - 1 else y
            val dn = if (y < OUT_H - 1) y + 1 else y
            for (x in 0 until OUT_W) {
                val lf = if (x > 0) x - 1 else x
                val rt = if (x < OUT_W - 1) x + 1 else x
                val c = pixels[y * OUT_W + x]
                val a = pixels[up * OUT_W + x]; val b = pixels[dn * OUT_W + x]
                val l = pixels[y * OUT_W + lf]; val r = pixels[y * OUT_W + rt]
                var res = 0xFF shl 24
                for (sh in intArrayOf(16, 8, 0)) {
                    val v = (c shr sh) and 0xFF
                    val avg = (((a shr sh) and 0xFF) + ((b shr sh) and 0xFF) + ((l shr sh) and 0xFF) + ((r shr sh) and 0xFF)) / 4
                    res = res or (lut[(v + (v - avg) * sharpen / 8).coerceIn(0, 255)] shl sh)
                }
                sharp[y * OUT_W + x] = res
            }
        }
    }
    private var compNs = 0L
    private var copyNs = 0L
    private var convNs = 0L
    private var n = 0

    /** Converts and sends one decoded frame (on the caller's thread); the caller closes the image. */
    @Synchronized
    private fun handle(image: android.media.Image) {
        if (!loggedFirst) { loggedFirst = true; AaLog.i("AaFrameEncoder: first image ${image.width}x${image.height} format ${image.format}") }
        try {
            val now = SystemClock.elapsedRealtime()
            // Frames come every 33 ms; a little slack so a 15 fps cap takes every second frame instead of every third.
            if (now - lastEncodeAt < 1000 / maxFps - 8) return
            lastEncodeAt = now
            val t0 = System.nanoTime()
            if (!bufferMode && !yuvVerified) com.motonav.link.settings.AppSettings.markYuvTrying(true)
            convert(image)
            if (!bufferMode && !yuvVerified) { yuvVerified = true; com.motonav.link.settings.AppSettings.markYuvTrying(false) }
            out.reset()
            val tc = System.nanoTime()
            small.compress(Bitmap.CompressFormat.JPEG, quality, out)
            compNs += System.nanoTime() - tc
            val jpeg = out.toByteArray()
            encodeNs.addAndGet(System.nanoTime() - t0)
            produced.incrementAndGet()
            bytes.addAndGet(jpeg.size.toLong())
            onJpeg(jpeg)
        } catch (e: Exception) {
            AaLog.w("AaFrameEncoder: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Sharpens and compresses the last frame again with the current settings (a changed setting shows at once on a still picture). */
    fun reencode() {
        Handler(thread.looper).post { reencodeNow() }
    }

    @Synchronized
    private fun reencodeNow() {
        if (produced.get() == 0) return
        try {
            sharpen()
            small.setPixels(sharp, 0, OUT_W, 0, 0, OUT_W, OUT_H)
            out.reset()
            small.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val jpeg = out.toByteArray()
            produced.incrementAndGet()
            bytes.addAndGet(jpeg.size.toLong())
            onJpeg(jpeg)
        } catch (e: Exception) {
            AaLog.w("AaFrameEncoder: re-encode: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Buffer mode: true if a frame is wanted now (the rate cap), so the decoder need not hand over the ones that would be dropped. */
    fun wantsFrame(): Boolean = SystemClock.elapsedRealtime() - lastEncodeAt >= 1000 / maxFps - 8

    /** Buffer mode: one decoded frame, from the codec's output. */
    fun submit(image: android.media.Image) = handle(image)

    /** Counts since the last call (about once a second). */
    fun takeStats(): JpegStats {
        val n = produced.get()
        val b = bytes.get()
        val ns = encodeNs.get()
        val d = n - lastCount
        val s = JpegStats(d, if (d > 0) ((b - lastBytes) / d).toInt() else 0, if (d > 0) ((ns - lastNs) / d / 1_000_000).toInt() else 0)
        lastCount = n; lastBytes = b; lastNs = ns
        return s
    }

    fun release() {
        runCatching { reader?.close() }
        thread.quitSafely()
    }

    companion object {
        const val SHARPEN = 5  // eighths
        const val OUT_W = 320
        const val OUT_H = 240
    }
}
