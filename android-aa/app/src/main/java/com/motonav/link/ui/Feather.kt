package com.motonav.link.ui

import android.graphics.Matrix
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.runtime.remember
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/*
 * The Metro "turnstile feather": a page does not arrive as one sheet. Each row swings in on a hinge left of the screen, the top row
 * first and the lower ones trailing, which gives the horizontal parallax. All rows share one vanishing point, the middle of the screen.
 * Angles, distances and timing are measured from a recording of the Metro launcher opening and closing its settings.
 */

enum class Swing { REST, ENTER, LEAVE }

/** The running page animation: which way, and how many milliseconds in. Read while drawing, so rows redraw without recomposing. */
class Feather(val swing: () -> Swing, val millis: () -> Float)

val LocalFeather = compositionLocalOf<Feather?> { null }

private const val ENTER_ROW_MS = 400f
private const val LEAVE_ROW_MS = 160f
/** Delay for a row at the very bottom of the screen; rows above it wait in proportion. */
private const val ENTER_TRAIL_MS = 370f
private const val LEAVE_TRAIL_MS = 150f
const val FEATHER_ENTER_MS = (ENTER_ROW_MS + ENTER_TRAIL_MS).toInt()
const val FEATHER_LEAVE_MS = (LEAVE_ROW_MS + LEAVE_TRAIL_MS).toInt()

private val Unfold = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val Fold = CubicBezierEasing(0.4f, 0f, 1f, 1f)

/** Makes this element one row of the page animation. Put it first in the modifier chain. */
fun Modifier.feather(): Modifier = composed {
    val feather = LocalFeather.current ?: return@composed this
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val matrix = remember { Matrix() }
    onPlaced { place[0] = it }.drawWithContent {
        val swing = feather.swing()
        val at = place[0]?.takeIf { it.isAttached }
        if (swing == Swing.REST || at == null) { drawContent(); return@drawWithContent }
        val screen = at.findRootCoordinates().size
        val pos = at.positionInRoot()
        val down = (pos.y / screen.height).coerceIn(0f, 1f)
        val entering = swing == Swing.ENTER
        val t = if (entering) (feather.millis() - down * ENTER_TRAIL_MS) / ENTER_ROW_MS else (feather.millis() - down * LEAVE_TRAIL_MS) / LEAVE_ROW_MS
        if (entering && t <= 0f || !entering && t >= 1f) return@drawWithContent // not here yet, or gone
        val p = t.coerceIn(0f, 1f)
        val w = screen.width.toFloat()
        val angle: Float
        val shift: Float
        if (entering) {
            val left = 1f - Unfold.transform(p)
            angle = 48f * left
            shift = 0.19f * w * left.pow(1.4f)
        } else {
            val gone = Fold.transform(p)
            angle = 85f * gone
            shift = 0.28f * w * gone
        }
        if (angle == 0f) { drawContent(); return@drawWithContent }
        val c = cos(Math.toRadians(angle.toDouble())).toFloat()
        val s = sin(Math.toRadians(angle.toDouble())).toFloat()
        val hinge = -0.245f * w
        val eye = 3.1f * w
        val midX = w / 2
        val midY = screen.height / 2f
        // Where a point of this row lands: turned about the hinge, then seen from in front of the middle of the screen.
        fun put(out: FloatArray, i: Int, x: Float, y: Float) {
            val r = pos.x + x - hinge
            val k = eye / (eye + r * s)
            out[i] = midX + (hinge + r * c + shift - midX) * k - pos.x
            out[i + 1] = midY + (pos.y + y - midY) * k - pos.y
        }
        val src = floatArrayOf(0f, 0f, size.width, 0f, size.width, size.height, 0f, size.height)
        val dst = FloatArray(8)
        for (i in 0 until 8 step 2) put(dst, i, src[i], src[i + 1])
        if (!matrix.setPolyToPoly(src, 0, dst, 0, 4)) return@drawWithContent // edge-on
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.save()
            canvas.nativeCanvas.concat(matrix)
            drawContent()
            canvas.nativeCanvas.restore()
        }
    }
}
