package com.motonav.link.ui

import android.graphics.BitmapFactory
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.motonav.link.Config
import com.motonav.link.BuildConfig
import com.motonav.link.aa.AaServerStarter
import com.motonav.link.aa.AaServerStopper
import com.motonav.link.aa.AaSession
import com.motonav.link.aa.AaState
import com.motonav.link.aa.EspLinkState
import com.motonav.link.ble.BleLink
import com.motonav.link.ble.BleSnapshot
import com.motonav.link.ble.ConnectionState
import com.motonav.link.settings.AA_DPI_MAX
import com.motonav.link.settings.AA_DPI_MIN
import com.motonav.link.settings.AppSettings
import com.motonav.link.settings.ThemeMode
import com.motonav.link.ui.theme.NavColors
import com.motonav.link.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the link is, in one glance: a short name for the list and a sentence for the display page. */
private enum class Stage(val title: String, val body: String) {
    PERMISSIONS("permissions needed", "RideCast needs Bluetooth and nearby Wi-Fi to reach your display, and notifications to show when it is running in the background."),
    NO_DISPLAY("not connected", "Power the display, then search for it. It shows \"Waiting for the phone\" when it is ready."),
    PAUSED("paused", "Android Auto is not being sent to the display."),
    SERVER_OFF("android auto's server is off", "Open Android Auto's settings, tap the three dots, then Start head unit server."),
    WIFI("joining the display's wi-fi", "If Android asks to connect to \"MotoNav-AA\", tap Connect. It only asks the first time."),
    STARTING("starting android auto", "Keep the phone unlocked for a few seconds."),
    LIVE("live", "Your display is showing Android Auto."),
}

private val Titles = listOf("display", "controls", "picture", "theme", "setup")

/** The everyday screen: a Metro pivot of five pages you swipe through in an endless loop. The accent colours open over it as a page of their own. */
@Composable
fun HomeScreen(resumeTick: Int, onRunSetup: () -> Unit) {
    val context = LocalContext.current
    val ble by BleLink.state.collectAsStateWithLifecycle()
    val aa by AaSession.link.status.collectAsStateWithLifecycle()
    val esp by AaSession.esp.status.collectAsStateWithLifecycle()
    val stream by AppSettings.aaStream.collectAsStateWithLifecycle()
    val accent by AppSettings.accent.collectAsStateWithLifecycle()

    val permsOk = remember(resumeTick) { Perm.missing(context).isEmpty() }
    LaunchedEffect(resumeTick) { Updater.checkNowAndThen() }
    LaunchedEffect(resumeTick, permsOk) { if (permsOk) BleLink.reconnectRemembered() }

    val connected = ble.connection == ConnectionState.CONNECTED
    val stage = when {
        !permsOk -> Stage.PERMISSIONS
        !connected -> Stage.NO_DISPLAY
        !stream -> Stage.PAUSED
        aa.state == AaState.SERVER_OFF -> Stage.SERVER_OFF
        esp.state != EspLinkState.CONNECTED -> Stage.WIFI
        aa.state == AaState.ACTIVE -> Stage.LIVE
        else -> Stage.STARTING
    }

    var accents by rememberSaveable { mutableStateOf(false) }
    val pager = rememberPagerState(Titles.size * PIVOT_LOOPS / 2) { Titles.size * PIVOT_LOOPS }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = !accents && pager.currentPage % Titles.size != 0) {
        // To the nearest display page: the loop has one on either side.
        val past = pager.currentPage % Titles.size
        scope.launch { pager.animateScrollToPage(pager.currentPage + if (past * 2 > Titles.size) Titles.size - past else -past) }
    }
    BackHandler(enabled = accents) { accents = false }

    // Opening RideCast (or coming back to it) plays the same swing. It is wound back while the app is out of sight.
    // Before Android 13 only a fresh start plays it: a return shows Android's screenshot of the page first (see MainActivity).
    val opening = remember { Animatable(0f) }
    val replays = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    LifecycleEventEffect(Lifecycle.Event.ON_START) { if (opening.value < 1f) scope.launch { opening.snapTo(0f); opening.animateTo(1f, tween(FEATHER_ENTER_MS, 120, LinearEasing)) } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (replays) scope.launch { opening.snapTo(0f) } }

    AnimatedContent(
        accents, Modifier.fillMaxSize().background(NavColors.Background), label = "page",
        transitionSpec = { EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished },
    ) { showAccents ->
        // 0 to 1 while this page comes in, 1 to 2 while it goes. The next page starts once the last one has folded away.
        val phase = transition.animateFloat({
            if (targetState == EnterExitState.Visible) tween(FEATHER_ENTER_MS, FEATHER_LEAVE_MS, LinearEasing) else tween(FEATHER_LEAVE_MS, 0, LinearEasing)
        }, label = "feather") { when (it) { EnterExitState.PreEnter -> 0f; EnterExitState.Visible -> 1f; EnterExitState.PostExit -> 2f } }
        val feather = remember {
            Feather(
                swing = {
                    val p = phase.value
                    when {
                        p < 1f -> Swing.ENTER
                        p > 1f -> Swing.LEAVE
                        !showAccents && opening.value < 1f -> Swing.ENTER
                        else -> Swing.REST
                    }
                },
                millis = {
                    val p = phase.value
                    if (p < 1f) p * FEATHER_ENTER_MS else if (p > 1f) (p - 1f) * FEATHER_LEAVE_MS else opening.value * FEATHER_ENTER_MS
                },
            )
        }
        CompositionLocalProvider(LocalFeather provides feather) {
            if (showAccents) MetroPage("accents", null) { AccentGrid(accent) { AppSettings.setAccent(it); accents = false } }
            else Column(Modifier.fillMaxSize().background(NavColors.Background).statusBarsPadding().padding(top = TopGap)) {
                Row(Modifier.feather().padding(start = PageMargin), verticalAlignment = Alignment.CenterVertically) {
                    Logo(20.dp)
                    Spacer(Modifier.width(6.5.dp))
                    Text("RIDE", color = NavColors.Text, fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
                    Text("CAST", color = NavColors.Text.copy(alpha = 0.35f), fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
                }
                PivotTitles(Titles, pager) { scope.launch { pager.animateScrollToPage(it) } }
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                    MetroPageBody {
                        when (page % Titles.size) {
                            0 -> DisplayPage(stage, ble, esp.state, aa.state, aa.fps, connected)
                            1 -> ButtonPage(connected)
                            2 -> PicturePage()
                            3 -> ThemePage(accent) { accents = true }
                            else -> SetupPage(aa.handshakeFailures, ble, onRunSetup)
                        }
                    }
                }
            }
        }
    }
}

// ---- display ----

@Composable
private fun DisplayPage(stage: Stage, ble: BleSnapshot, esp: EspLinkState, aa: AaState, fps: Int, connected: Boolean) {
    val context = LocalContext.current
    val stream by AppSettings.aaStream.collectAsStateWithLifecycle()
    val flip by AppSettings.flip.collectAsStateWithLifecycle()
    if (stage == Stage.LIVE) {
        LivePreview()
        MetroHint("Tap and drag on the picture to use Android Auto from here.")
    } else MetroBody(stage.body)
    when (stage) {
        Stage.PERMISSIONS -> MissingPermissions()
        Stage.NO_DISPLAY -> DisplaySearch(ble)
        Stage.SERVER_OFF -> MetroButton("open android auto settings") { AaServerStarter.openAndroidAutoSettings(context) }
        Stage.WIFI -> if (esp == EspLinkState.FAILED) MetroButton("try again") { AaSession.esp.start() } else MetroBusy()
        Stage.STARTING -> MetroBusy()
        else -> Unit
    }
    val updates by Updater.state.collectAsStateWithLifecycle()
    if (updates.appUpdate || updates.boardUpdate) MetroHint("RideCast ${updates.latest?.version} is available. Update on the setup page.")
    MetroToggle("Show android auto on the display", stream, "Starts by itself when the display connects.") { AppSettings.setAaStream(it) }
    MetroToggle("Rotate the display 180\u00B0", flip, "For a display mounted upside down. Touch follows.") { AppSettings.setFlip(it) }
    MetroValue("Display", if (connected) ble.targetName ?: Config.DEVICE_NAME else if (ble.reconnecting) "reconnecting" else "not connected")
    MetroValue("Display wi-fi", when (esp) { EspLinkState.CONNECTED -> "sending picture"; EspLinkState.JOINING -> "joining"; EspLinkState.FAILED -> "failed"; EspLinkState.OFF -> "idle" },
        if (esp == EspLinkState.FAILED) NavColors.Bad else NavColors.Text)
    MetroValue("Android Auto", when (aa) { AaState.ACTIVE -> "running"; AaState.CONNECTING -> "connecting"; AaState.SERVER_OFF -> "server off"; AaState.IDLE -> "idle" },
        if (aa == AaState.SERVER_OFF) NavColors.Warn else NavColors.Text)
    if (stage == Stage.LIVE) MetroValue("Pictures a second", "$fps")
}

/** Asks for what is missing. Android stops showing its prompt after two refusals, so then the button opens the app's settings. */
@Composable
private fun MissingPermissions() {
    val context = LocalContext.current
    var refused by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refused = Perm.missing(context).isNotEmpty() }
    MetroValue("Still needed", Perm.missing(context).joinToString { it.title }, NavColors.Warn)
    if (refused) MetroButton("open app settings") {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    } else MetroButton("allow") { launcher.launch(Perm.missing(context).flatMap { it.permissions.toList() }.distinct().toTypedArray()) }
}

/** What the display shows right now, about 8 times a second. Touch and drag on it work like the display's own touch. */
@Composable
private fun LivePreview() {
    var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) {
        var last: ByteArray? = null
        while (true) {
            val j = AaSession.latest.get()
            if (j != null && j !== last) {
                last = j
                bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(j, 0, j.size)?.asImageBitmap() }
            }
            delay(120)
        }
    }
    Box(
        Modifier.feather().padding(bottom = 7.dp).fillMaxWidth().aspectRatio(4f / 3f).background(NavColors.SurfaceHigh)
            .pointerInput(Unit) {
                awaitEachGesture {
                    fun at(p: Offset) =
                        "${(p.x / size.width * 320).toInt().coerceIn(0, 319)}:${(p.y / size.height * 240).toInt().coerceIn(0, 239)}"
                    val down = awaitFirstDown()
                    down.consume()
                    AaSession.link.sendControl("td:" + at(down.position))
                    var pos = down.position
                    var lastSent = System.currentTimeMillis()
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull() ?: break
                        c.consume()
                        if (!c.pressed) break
                        pos = c.position
                        val now = System.currentTimeMillis()
                        if (now - lastSent >= 15) { lastSent = now; AaSession.link.sendControl("tm:" + at(pos)) }
                    }
                    AaSession.link.sendControl("tu:" + at(pos))
                }
            },
    ) {
        bmp?.let { Image(it, "Android Auto preview, touch to use", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }
}

// ---- controls ----

@Composable
private fun ButtonPage(connected: Boolean) {
    val oneButton by AppSettings.oneButton.collectAsStateWithLifecycle()
    MetroToggle("One button for the apps", oneButton, "Each press of the display's button opens the next app: maps, music, phone. When off, it always opens maps.") { AppSettings.setOneButton(it) }
    MetroSubItem("press the button", if (oneButton) "next app: maps, music, phone" else "maps")
    MetroSubItem("hold the button", "back, after 0.6 seconds")
    MetroSubItem("tap the display", "opens what you touch")
    MetroSubItem("drag on the display", "scrolls, like a phone")
    Spacer(Modifier.height(4.dp))
    MetroLabel("Touch calibration")
    Spacer(Modifier.height(5.5.dp))
    MetroButton("calibrate touch", enabled = connected) { BleLink.sendLatest("cal", "{\"t\":\"cal\"}".toByteArray()) }
    MetroHint(if (connected) "For when touches land off target. Press the four targets on the display firmly with a fingertip. It takes about 15 seconds."
        else "Connect the display first.")
}

// ---- personalisation ----

private enum class PictureMode(val label: String, val tune: AppSettings.Tune) {
    SMOOTH("smooth", AppSettings.Tune(quality = 70, fps = 30, sharpen = 3, brightness = 0)),
    BALANCED("balanced", AppSettings.Tune()),
    SHARP("sharp", AppSettings.Tune(quality = 95, fps = 15, sharpen = 8, brightness = 0)),
}

@Composable
private fun PicturePage() {
    val dpi by AppSettings.aaDpi.collectAsStateWithLifecycle()
    val theme by AppSettings.theme.collectAsStateWithLifecycle()
    val tune by AppSettings.tune.collectAsStateWithLifecycle()
    var drag by remember(dpi) { mutableStateOf(dpi.toFloat()) }
    val mode = PictureMode.entries.firstOrNull { it.tune == tune }
    fun rounded() = Math.round(drag / 10) * 10
    MetroSlider("Text size: ${rounded()}", drag, AA_DPI_MIN.toFloat()..AA_DPI_MAX.toFloat(), (AA_DPI_MAX - AA_DPI_MIN) / 10 - 1, { drag = it }) {
        AppSettings.setAaDpi(rounded())
    }
    MetroHint("Android Auto restarts for a few seconds when you let go.")
    MetroPicker("Quality", if (mode == null) listOf(null) + PictureMode.entries else PictureMode.entries, mode, { it?.label ?: "custom" }) { if (it != null) AppSettings.setTune(it.tune) }
    MetroHint("Smooth shows more pictures a second, sharp shows more detail.")
    MetroPicker("Android Auto day or night", ThemeMode.entries, theme, { it.label.lowercase() }) { AppSettings.setTheme(it) }
    MetroHint("System follows your phone's dark mode.")
}

@Composable
private fun ThemePage(accent: Int, openAccents: () -> Unit) {
    val look by AppSettings.appLook.collectAsStateWithLifecycle()
    MetroBody("Change the background and accent color of RideCast. Android Auto keeps its own colors.")
    MetroPicker("Appearance", listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM), look, { it.label.lowercase() }) { AppSettings.setAppLook(it) }
    MetroField("Accent color", accentName(accent), Color(accent), openAccents)
}

// ---- system ----

@Composable
private fun SetupPage(failures: Int, ble: BleSnapshot, onRunSetup: () -> Unit) {
    val context = LocalContext.current
    var helperOn by remember { mutableStateOf(AaServerStarter.isEnabled(context)) }
    var closesAa by remember { mutableStateOf(AaServerStopper.isEnabled(context)) }
    LaunchedEffect(Unit) { while (true) { helperOn = AaServerStarter.isEnabled(context); closesAa = AaServerStopper.isEnabled(context); delay(1500) } }
    AndroidAutoVersion(failures)
    MetroValue("Server helper", if (helperOn) "On" else "Off")
    MetroButton(if (helperOn) "accessibility settings" else "turn on the helper") { AaServerStarter.openSettingsScreen(context) }
    MetroHint(if (helperOn) "RideCast restarts Android Auto's server for you."
        else "You start Android Auto's server by hand when it stops. The helper can press that menu item for you.")
    MetroValue("Close android auto with RideCast", if (closesAa) "On" else "Off")
    MetroButton(if (closesAa) "notification access" else "allow notification access") { AaServerStopper.openSettingsScreen(context) }
    MetroHint(if (closesAa) "When RideCast closes, it also stops Android Auto's server. Start the server again for the next ride."
        else "Android Auto's server keeps running after RideCast closes. With notification access, RideCast presses Stop on the server's notification for you. It ignores all others.")
    MetroLabel("Head unit server")
    Spacer(Modifier.height(5.5.dp))
    MetroButton("open android auto settings") { AaServerStarter.openAndroidAutoSettings(context) }
    MetroHint("Tap the three dots there, then Start head unit server.")
    MetroLabel("Setup")
    Spacer(Modifier.height(5.5.dp))
    MetroButton("run setup again", onClick = onRunSetup)
    MetroHint("Permissions, display and Android Auto, step by step.")
    MetroButton("forget this display", enabled = ble.targetAddress != null) { BleLink.disconnect() }
    MetroHint(if (ble.targetAddress != null) "Disconnects ${ble.targetName ?: Config.DEVICE_NAME} and stops reconnecting to it." else "No display is remembered.")
    UpdateSection(ble.connection == ConnectionState.CONNECTED)
    MetroValue("About", "RideCast v${BuildConfig.VERSION_NAME}")
    MetroHint("Free software under the GNU AGPL 3.0. The Inter typeface is under the SIL Open Font License 1.1. Android Auto is a trademark of Google LLC; RideCast is not affiliated with Google.")
}
