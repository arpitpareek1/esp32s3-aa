package com.motonav.link.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/** How large Android Auto draws its screen on the small ESP32 display: the density (dpi) announced to it. */
const val AA_DPI_MIN = 120
const val AA_DPI_MAX = 400

enum class AaSize(val label: String, val dpi: Int) { SMALL("Small", 160), MEDIUM("Medium", 240), LARGE("Large", 320) }

/** User preferences, persisted in SharedPreferences and observable as flows. */
object AppSettings {
    private lateinit var prefs: SharedPreferences

    private val _theme = MutableStateFlow(ThemeMode.SYSTEM)
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    /** Stream Android Auto to the ESP32 display whenever the ESP32 is connected. */
    private val _flip = MutableStateFlow(false)
    /** The display turned 180 degrees (for mounting it upside down). */
    val flip: StateFlow<Boolean> = _flip.asStateFlow()

    /** Picture tuning for testing: JPEG quality, frames a second at most, sharpening in eighths. */
    data class Tune(val quality: Int = 88, val fps: Int = 24, val sharpen: Int = 5, val brightness: Int = 0)
    private val _tune = MutableStateFlow(Tune())
    val tune: StateFlow<Tune> = _tune.asStateFlow()

    fun setTune(t: Tune) {
        _tune.value = t
        prefs.edit().putInt("tuneQ", t.quality).putInt("tuneFps", t.fps).putInt("tuneSharp", t.sharpen).putInt("tuneBright", t.brightness).apply()
    }

    private val _aaStream = MutableStateFlow(true)
    val aaStream: StateFlow<Boolean> = _aaStream.asStateFlow()

    /** Android Auto's screen density: higher means bigger text and buttons. Was Small/Medium/Large (160/240/320). */
    private val _oneButton = MutableStateFlow(true)
    /** The display's button steps through Maps, Music and Phone. */
    val oneButton: StateFlow<Boolean> = _oneButton.asStateFlow()

    private val _accent = MutableStateFlow(0xFF1BA1E2.toInt())
    /** The app's accent colour (ARGB), chosen on the theme page. */
    val accent: StateFlow<Int> = _accent.asStateFlow()
    private val _appLook = MutableStateFlow(ThemeMode.DARK)
    /** The app's own background. Android Auto's day/night is the separate [theme]. */
    val appLook: StateFlow<ThemeMode> = _appLook.asStateFlow()

    private val _aaDpi = MutableStateFlow(240)
    val aaDpi: StateFlow<Int> = _aaDpi.asStateFlow()

    /** False until the first-run setup has been completed (or when the user runs it again). */
    private val _onboarded = MutableStateFlow(false)
    val onboarded: StateFlow<Boolean> = _onboarded.asStateFlow()

    /** The onboarding screen the user is on, so leaving the app mid-setup (to Android Auto's settings) loses nothing. */
    private val _onboardStep = MutableStateFlow(0)
    val onboardStep: StateFlow<Int> = _onboardStep.asStateFlow()

    /** The ESP32 to reconnect to when the app starts; cleared by a user Disconnect. */
    var rememberedDevice: Pair<String, String>?
        get() {
            val address = prefs.getString("deviceAddress", null) ?: return null
            return address to (prefs.getString("deviceName", null) ?: "AA-ESP32")
        }
        set(value) {
            prefs.edit().putString("deviceAddress", value?.first).putString("deviceName", value?.second).apply()
        }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _theme.value = enumOr(prefs.getString("theme", null), ThemeMode.SYSTEM)
        _aaStream.value = prefs.getBoolean("aaStream", true)
        if (prefs.getBoolean("yuvTrying", false)) prefs.edit().putBoolean("buffers", true).putBoolean("yuvTrying", false).commit()
        decodeToBuffers = prefs.getBoolean("buffers", false)
        _flip.value = prefs.getBoolean("flip", false)
        _tune.value = Tune(prefs.getInt("tuneQ", 88), prefs.getInt("tuneFps", 24), prefs.getInt("tuneSharp", 5), prefs.getInt("tuneBright", 0))
        _aaDpi.value = if (prefs.contains("aaDpi")) prefs.getInt("aaDpi", 240) else enumOr(prefs.getString("aaSize", null), AaSize.MEDIUM).dpi
        _oneButton.value = prefs.getBoolean("oneButton", true)
        _accent.value = prefs.getInt("accent", 0xFF1BA1E2.toInt())
        _appLook.value = enumOr(prefs.getString("appLook", null), if (prefs.getBoolean("appLight", false)) ThemeMode.LIGHT else ThemeMode.DARK)
        _onboarded.value = prefs.getBoolean("onboarded", false)
        _onboardStep.value = prefs.getInt("onboardStep", 0)
    }

    /**
     * Some phones (Android 11 here) give an ImageReader frames in a vendor layout it cannot read, and Android kills the
     * app for it. The YUV reading is marked as "trying" before the first frame and cleared after it; a start that finds the mark
     * still set means that crash happened, so from then on the decoder hands frames over as buffers (MediaCodec.getOutputImage).
     */
    var decodeToBuffers: Boolean = false
        private set

    fun markYuvTrying(trying: Boolean) {
        prefs.edit().putBoolean("yuvTrying", trying).commit()
    }

    fun setOnboardStep(step: Int) {
        _onboardStep.value = step
        prefs.edit().putInt("onboardStep", step).apply()
    }

    fun setOnboarded(done: Boolean) {
        _onboarded.value = done
        prefs.edit().putBoolean("onboarded", done).apply()
        setOnboardStep(0)
    }

    /** Light/dark as the app shows it (System follows the phone). Android Auto's night mode follows it. */
    fun isDark(): Boolean = when (_theme.value) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM ->
            android.content.res.Resources.getSystem().configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    fun setTheme(mode: ThemeMode) {
        _theme.value = mode
        prefs.edit().putString("theme", mode.name).apply()
    }

    fun setAaDpi(dpi: Int) {
        val d = dpi.coerceIn(AA_DPI_MIN, AA_DPI_MAX)
        _aaDpi.value = d
        prefs.edit().putInt("aaDpi", d).apply()
    }

    fun setOneButton(on: Boolean) {
        _oneButton.value = on
        prefs.edit().putBoolean("oneButton", on).apply()
    }

    fun setAccent(argb: Int) {
        _accent.value = argb
        prefs.edit().putInt("accent", argb).apply()
    }

    fun setAppLook(mode: ThemeMode) {
        _appLook.value = mode
        prefs.edit().putString("appLook", mode.name).apply()
    }

    fun setFlip(on: Boolean) {
        _flip.value = on
        prefs.edit().putBoolean("flip", on).apply()
    }

    fun setAaStream(enabled: Boolean) {
        _aaStream.value = enabled
        prefs.edit().putBoolean("aaStream", enabled).apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default
}
