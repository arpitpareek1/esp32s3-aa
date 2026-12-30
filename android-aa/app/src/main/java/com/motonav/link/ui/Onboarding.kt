package com.motonav.link.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.motonav.link.Config
import com.motonav.link.aa.AaServerStarter
import com.motonav.link.aa.AaSession
import com.motonav.link.aa.AaState
import com.motonav.link.ble.BleLink
import com.motonav.link.ble.ConnectionState
import com.motonav.link.settings.AppSettings
import com.motonav.link.ui.theme.NavColors

private const val STEPS = 5 // welcome, permissions, display, android auto, ready

/** First-run guide: five short pages that get the user from install to a live picture. */
@Composable
fun Onboarding(resumeTick: Int, onDone: () -> Unit) {
    val step by AppSettings.onboardStep.collectAsStateWithLifecycle()
    var forward by remember { mutableStateOf(true) }
    fun go(to: Int) { forward = to > step; AppSettings.setOnboardStep(to.coerceIn(0, STEPS - 1)) }
    BackHandler(enabled = step > 0) { go(step - 1) }

    AnimatedContent(
        targetState = step,
        transitionSpec = {
            val dir = if (forward) 1 else -1
            (slideInHorizontally { it / 4 * dir } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 * dir } + fadeOut())
        },
        modifier = Modifier.fillMaxSize().background(NavColors.Background),
        label = "step",
    ) { s ->
        when (s) {
            0 -> WelcomeStep { go(1) }
            1 -> PermissionsStep(resumeTick, onBack = { go(0) }, onNext = { go(2) })
            2 -> DisplayStep(resumeTick, onBack = { go(1) }, onNext = { go(3) })
            3 -> AndroidAutoStep(onBack = { go(2) }, onNext = { go(4) })
            else -> ReadyStep(onBack = { go(3) }, onFinish = onDone)
        }
    }
}

@Composable
private fun Step(number: Int, title: String, intro: String, onBack: (() -> Unit)?, buttons: @Composable () -> Unit, content: @Composable () -> Unit) {
    MetroPage("setup $number of $STEPS", title, footer = {
        Column {
            MetroProgress(number / STEPS.toFloat())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons()
                if (onBack != null) MetroButton("back", onClick = onBack)
            }
        }
    }) {
        MetroBody(intro)
        content()
    }
}

@Composable
private fun WelcomeStep(onNext: () -> Unit) {
    Step(1, "welcome", "Android Auto for your handlebars. Your phone runs Android Auto and sends the picture to a small display on your bike.", null,
        buttons = { MetroButton("get started", onClick = onNext) }) {
        Spacer(Modifier.height(8.dp))
        LinkIllustration()
        MetroSubItem("maps, music and calls", "Everything Android Auto shows, on a 2.4\" display you can read at a glance.")
        MetroSubItem("hands off the phone", "Tap and drag on the display itself. Its button opens your apps and goes back.")
        MetroSubItem("nothing else to install", "RideCast runs on the phone. The display only needs power.")
        MetroHint("Setup takes about two minutes.")
    }
}

@Composable
private fun PermissionsStep(resumeTick: Int, onBack: () -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true; tick++ }
    val missing = remember(resumeTick, tick) { Perm.missing(context) }
    val ok = missing.isEmpty()
    Step(2, "permissions", "RideCast only asks for what it needs to find the display and talk to it. It never reads your location.", onBack,
        buttons = {
            when {
                ok -> MetroButton("continue", onClick = onNext)
                asked -> MetroButton("open app settings") {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }
                else -> MetroButton("allow") { launcher.launch(missing.flatMap { it.permissions.toList() }.distinct().toTypedArray()) }
            }
        }) {
        Perm.entries.forEach { p ->
            val granted = p !in missing
            MetroValue(p.title, if (granted) "allowed" else "not allowed yet", if (granted) NavColors.Accent else NavColors.Text)
            MetroHint(p.why)
        }
        if (asked && !ok) MetroBody("Still off: ${missing.joinToString { it.title }}. Open app settings and allow it under Permissions or Notifications.", NavColors.Warn)
    }
}

@Composable
private fun DisplayStep(resumeTick: Int, onBack: () -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    val ble by BleLink.state.collectAsStateWithLifecycle()
    LaunchedEffect(resumeTick) { if (Perm.BLUETOOTH.granted(context)) BleLink.reconnectRemembered() }
    val connected = ble.connection == ConnectionState.CONNECTED
    Step(3, "display", "Power the display. When it shows \"Waiting for the phone\", it is ready to be found.", onBack,
        buttons = { MetroButton("continue", enabled = connected, onClick = onNext) }) {
        if (connected) MetroValue("Connected to", ble.targetName ?: Config.DEVICE_NAME, NavColors.Accent) else DisplaySearch(ble)
        MetroHint("No pairing prompt appears. The link is private to your phone while it is connected.")
    }
}

@Composable
private fun AndroidAutoStep(onBack: () -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    val aa by AaSession.link.status.collectAsStateWithLifecycle()
    var helperOn by remember { mutableStateOf(AaServerStarter.isEnabled(context)) }
    LaunchedEffect(Unit) { while (true) { helperOn = AaServerStarter.isEnabled(context); kotlinx.coroutines.delay(1000) } }
    val serverUp = aa.state != AaState.SERVER_OFF && aa.state != AaState.IDLE
    Step(4, "android auto", "RideCast acts as the car. Android Auto has a built-in developer option for that, and it must be switched on once.", onBack,
        buttons = { MetroButton(if (serverUp) "continue" else "do this later", onClick = onNext) }) {
        MetroValue("Head unit server", if (serverUp) "running" else "not running yet", if (serverUp) NavColors.Accent else NavColors.Warn)
        if (!serverUp) {
            MetroButton("open android auto settings") { AaServerStarter.openAndroidAutoSettings(context) }
            MetroSubItem("1. open the settings", "Use the button above.")
            MetroSubItem("2. start the server", "Tap the three dots at the top right, then Start head unit server.")
            MetroSubItem("3. come back here", "This page notices it by itself.")
            MetroHint("Don't see that menu item? In Android Auto's settings, tap the Version row ten times to unlock developer mode, then try again.")
        }
        AndroidAutoVersion(aa.handshakeFailures)
        MetroValue("Server helper (optional)", if (helperOn) "On" else "Off")
        if (!helperOn) MetroButton("turn on the helper") { AaServerStarter.openSettingsScreen(context) }
        MetroHint("An Accessibility helper can press that menu item whenever the server has stopped. It only acts inside Android Auto's settings, reads nothing else and sends nothing anywhere.")
    }
}

@Composable
private fun ReadyStep(onBack: () -> Unit, onFinish: () -> Unit) {
    Step(5, "ready to ride", "RideCast starts by itself whenever the display is on and connected. Three things to know:", onBack,
        buttons = { MetroButton("finish", onClick = onFinish) }) {
        MetroSubItem("allow the wi-fi, once", "Android asks to connect to \"MotoNav-AA\", the display's own network. Tap Connect. Your normal internet keeps working.")
        MetroSubItem("start with the phone unlocked", "Once the picture is on the display, you can lock the phone.")
        MetroSubItem("use the display", "Tap to open, drag to scroll. Press the button for maps, music or phone, and hold it to go back.")
    }
}
