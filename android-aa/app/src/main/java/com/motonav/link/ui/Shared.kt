package com.motonav.link.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import com.motonav.link.aa.AndroidAutoInfo
import com.motonav.link.ble.BleLink
import com.motonav.link.ble.BleSnapshot
import com.motonav.link.ble.ConnectionState
import com.motonav.link.ui.theme.NavColors

/** The app mark: a white navigation arrow on an accent-coloured square. */
@Composable
fun Logo(size: Dp, modifier: Modifier = Modifier) {
    val accent = NavColors.Accent
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        drawRect(accent)
        drawPath(Path().apply {
            moveTo(s * 0.5f, s * 0.2f); lineTo(s * 0.76f, s * 0.78f); lineTo(s * 0.5f, s * 0.64f); lineTo(s * 0.24f, s * 0.78f); close()
        }, Color.White)
    }
}

/** Phone and display with a line between them, for the welcome screen. */
@Composable
fun LinkIllustration() {
    val accent = NavColors.Accent
    val ink = NavColors.Text
    Canvas(Modifier.fillMaxWidth().height(130.dp).padding(bottom = 14.dp)) {
        val h = size.height
        val line = Stroke(2.5.dp.toPx())
        val inset = 1.25.dp.toPx()
        val pw = h * 0.55f
        val dw = h * 1.15f
        val dh = dw * 0.75f
        val dy = (h - dh) / 2
        val dx = size.width - dw
        drawRect(ink, Offset(inset, inset), Size(pw, h - 2 * inset), style = line)
        drawRect(accent, Offset(pw * 0.18f, h * 0.14f), Size(pw * 0.68f, h * 0.3f))
        drawRect(ink, Offset(dx - inset, dy), Size(dw, dh), style = line)
        drawRect(accent, Offset(dx + dw * 0.08f, dy + dh * 0.11f), Size(dw * 0.82f, dh * 0.78f))
        drawLine(ink, Offset(pw + 16.dp.toPx(), h / 2), Offset(dx - 16.dp.toPx(), h / 2), 2.5.dp.toPx(), StrokeCap.Butt)
    }
}

@Composable
fun MetroBusy() {
    LinearProgressIndicator(Modifier.feather().fillMaxWidth().padding(top = 2.dp, bottom = 14.dp), color = NavColors.Accent, trackColor = NavColors.SurfaceHigh, strokeCap = StrokeCap.Butt)
}

/** Finding and connecting the display: the search button, the progress line and the displays found. */
@Composable
fun DisplaySearch(ble: BleSnapshot) {
    val context = LocalContext.current
    var scanned by remember { mutableStateOf(false) }
    when {
        !ble.bluetoothOn -> MetroButton("turn on bluetooth") {
            try { context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) {}
        }
        ble.connection == ConnectionState.CONNECTING || ble.reconnecting -> { MetroLabel("Connecting"); MetroBusy() }
        ble.scanning -> { MetroLabel("Searching"); MetroBusy() }
        else -> MetroButton("search for the display") { scanned = true; BleLink.startScan() }
    }
    ble.devices.forEach { d ->
        Row(Modifier.fillMaxWidth().clickable { BleLink.connect(d) }, verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Column { MetroSubItem(d.name, "tap to connect \u00B7 signal ${d.rssi} dBm") }
        }
    }
    if (scanned && !ble.scanning && ble.devices.isEmpty() && ble.connection == ConnectionState.DISCONNECTED) {
        Text("Nothing found. Check the display has power, is close to the phone, and is not linked to another phone.",
            color = NavColors.Warn, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.feather().padding(bottom = 12.dp))
    }
    ble.error?.let { Text(it, color = NavColors.Bad, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.feather().padding(bottom = 12.dp)) }
}

/**
 * Android Auto's own version and whether it is new enough. RideCast cannot ask the Play Store whether an update exists, so it shows
 * the installed version, warns when it is older than the one RideCast was tested with, and opens the store page to update.
 * [failures] is the number of handshakes in a row Android Auto did not answer: an outdated Android Auto does that.
 */
@Composable
fun AndroidAutoVersion(failures: Int = 0) {
    val context = LocalContext.current
    var version by remember { mutableStateOf(AndroidAutoInfo.version(context)) }
    LaunchedEffect(Unit) { while (true) { version = AndroidAutoInfo.version(context); kotlinx.coroutines.delay(2000) } }
    val v = version
    val old = v != null && AndroidAutoInfo.isOlderThanTested(v)
    val silent = v != null && failures >= 2
    MetroValue("Android Auto version", if (v == null) "not installed" else v.ifBlank { "unknown" },
        if (v == null) NavColors.Bad else if (old || silent) NavColors.Warn else NavColors.Text)
    MetroButton(if (v == null) "install android auto" else if (old || silent) "update android auto" else "check for updates") { AndroidAutoInfo.openPlayStore(context) }
    MetroHint(
        when {
            v == null -> "RideCast needs Android Auto. Install it from the Play Store."
            silent -> "Android Auto is not answering. An out-of-date Android Auto is the usual cause: update it, then come back."
            old -> "RideCast was tested with Android Auto ${AndroidAutoInfo.TESTED_MAJOR} or newer. Older versions may fail to connect: update it."
            else -> "An old version can stop RideCast from connecting."
        },
    )
}
