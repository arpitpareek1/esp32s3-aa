package com.motonav.link.ui

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.motonav.link.ble.LinkService
import com.motonav.link.settings.AppSettings
import com.motonav.link.settings.ThemeMode
import com.motonav.link.system.SystemState
import com.motonav.link.ui.theme.MotoNavTheme

class MainActivity : ComponentActivity() {

    /** Bumped on every resume so screens re-check permissions and the helper. */
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android would show a screenshot of the last page while reopening the app, doubling with the page's swing-in.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        setContent {
            val onboarded by AppSettings.onboarded.collectAsStateWithLifecycle()
            val accent by AppSettings.accent.collectAsStateWithLifecycle()
            val look by AppSettings.appLook.collectAsStateWithLifecycle()
            // The app's own look; Android Auto's day / night is a separate setting.
            val light = when (look) {
                ThemeMode.SYSTEM -> !isSystemInDarkTheme()
                ThemeMode.LIGHT -> true
                ThemeMode.DARK -> false
            }
            DisposableEffect(light) {
                val bars = if (light) SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT) else SystemBarStyle.dark(Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose { }
            }
            MotoNavTheme(!light, accent = androidx.compose.ui.graphics.Color(accent)) {
                if (onboarded) HomeScreen(resumeTick, onRunSetup = { AppSettings.setOnboarded(false) })
                else Onboarding(resumeTick, onDone = { AppSettings.setOnboarded(true) })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SystemState.setAppVisible(true)
        LinkService.start(this) // keeps the ESP32 link working with the phone locked
    }

    override fun onStop() {
        SystemState.setAppVisible(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}
