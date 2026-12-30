// Written for MotoNav.
package com.motonav.link.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.motonav.link.BuildConfig
import com.motonav.link.aa.AaSession
import com.motonav.link.log.LogBook
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A file of a GitHub release. [sha256] is GitHub's own checksum of it, when it gives one. */
data class ReleaseFile(val url: String, val sha256: String?)

data class Release(val version: String, val apk: ReleaseFile?, val firmware: ReleaseFile?, val signature: ReleaseFile?)

data class UpdateState(
    val checking: Boolean = false,
    /** The newest release on GitHub, once a check has worked. */
    val latest: Release? = null,
    /** GitHub was reached and has no release yet. */
    val noRelease: Boolean = false,
    /** The connected display's firmware version; null when not connected, or older than this feature. */
    val board: String? = null,
    /** What is being done now, with its progress (0 to 1). */
    val work: String? = null,
    val progress: Float = 0f,
    val message: String? = null,
    val failed: Boolean = false,
) {
    val appUpdate: Boolean get() = latest?.apk != null && isNewer(latest.version, BuildConfig.VERSION_NAME)
    val boardUpdate: Boolean get() = board != null && latest?.firmware != null && latest.signature != null && isNewer(latest.version, board)
}

/** Whether version [a] ("1.2.0") is newer than [b]. */
fun isNewer(a: String, b: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/**
 * Updates from the project's GitHub releases. The app's APK goes to Android's installer, which asks the user and only accepts one
 * signed with the same key. The display has no internet: its firmware is downloaded here and sent over its Wi-Fi, and the
 * display itself refuses firmware that is not signed with the release key.
 */
object Updater {
    private const val RELEASES = "https://api.github.com/repos/arpitpareek1/esp32s3-aa/releases/latest"
    private const val CHECK_EVERY_MS = 6 * 60 * 60_000L
    private const val MAX_BYTES = 100_000_000

    /** Debug builds can point this at a test server (see NavApp). */
    var releasesUrl = RELEASES

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var checkedAt = 0L

    fun setBoardVersion(version: String?) = _state.update { it.copy(board = version) }

    /** Quietly looks for a release when the app is opened, at most every few hours. */
    fun checkNowAndThen() {
        if (checkedAt == 0L || SystemClock.elapsedRealtime() - checkedAt > CHECK_EVERY_MS) check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (_state.value.checking || _state.value.work != null) return
        _state.update { it.copy(checking = true, message = null, failed = false) }
        scope.launch {
            try {
                val release = withContext(Dispatchers.IO) { latestRelease() }
                checkedAt = SystemClock.elapsedRealtime()
                _state.update { it.copy(checking = false, latest = release, noRelease = release == null) }
            } catch (e: Exception) {
                LogBook.app("[UPDATE] check failed: $e")
                _state.update { it.copy(checking = false, failed = !quiet, message = if (quiet) null else "Could not reach GitHub. Check the phone's internet and try again.") }
            }
        }
    }

    /** Null when there is no release yet. */
    private fun latestRelease(): Release? {
        val c = open(releasesUrl)
        try {
            if (c.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${c.responseCode}")
            val json = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = json.getJSONArray("assets")
            fun file(suffix: String): ReleaseFile? = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(suffix) }
                ?.let { ReleaseFile(it.getString("browser_download_url"), it.optString("digest").removePrefix("sha256:").takeIf { d -> d.length == 64 }) }
            return Release(json.getString("tag_name").removePrefix("v"), file(".apk"), file(".bin"), file(".bin.sig"))
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "RideCast")
    }

    private fun download(file: ReleaseFile, to: File, onProgress: (Float) -> Unit = {}) {
        val c = open(file.url)
        val sha = MessageDigest.getInstance("SHA-256")
        try {
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("The download failed (HTTP ${c.responseCode}).")
            val total = c.contentLength
            var done = 0
            c.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        sha.update(buffer, 0, n)
                        done += n
                        if (done > MAX_BYTES) throw IOException("The download is too large.")
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("The download stopped early.")
        } finally {
            c.disconnect()
        }
        val hex = sha.digest().joinToString("") { "%02x".format(it) }
        if (file.sha256 != null && !file.sha256.equals(hex, true)) throw IOException("The download is damaged. Try again.")
    }

    private fun work(what: String, block: suspend () -> String?) {
        if (_state.value.work != null) return
        _state.update { it.copy(work = what, progress = 0f, message = null, failed = false) }
        scope.launch {
            val (message, failed) = try {
                block() to false
            } catch (e: Exception) {
                LogBook.app("[UPDATE] $what failed: $e")
                (if (e is IOException && e.message != null) e.message else "The update failed.") to true
            }
            _state.update { it.copy(work = null, message = message, failed = failed) }
        }
    }

    private fun progress(p: Float) = _state.update { it.copy(progress = p.coerceIn(0f, 1f)) }

    // ---- the app ----

    fun updateApp(context: Context) {
        val app = context.applicationContext
        val apk = _state.value.latest?.apk ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(message = "Allow RideCast to install updates, then come back and tap update again.", failed = false) }
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
            return
        }
        work("Downloading RideCast") {
            val file = File(app.cacheDir, "update.apk")
            withContext(Dispatchers.IO) {
                try {
                    download(apk, file, ::progress)
                    install(app, file)
                } finally {
                    file.delete()
                }
            }
            "Confirm the update in Android's window. RideCast closes while it installs."
        }
    }

    private fun install(app: Context, apk: File) {
        val action = "${app.packageName}.INSTALL_STATUS"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let { app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return // the result comes later
                    }
                    PackageInstaller.STATUS_SUCCESS -> Unit
                    PackageInstaller.STATUS_FAILURE_ABORTED -> _state.update { it.copy(message = "The update was cancelled.", failed = false) }
                    else -> {
                        LogBook.app("[UPDATE] install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                        _state.update {
                            it.copy(failed = true, message = if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INVALID)
                                "Android refused the update: it is not signed with the same key as this app." else "Android could not install the update.")
                        }
                    }
                }
                app.unregisterReceiver(this)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName) }
        installer.openSession(installer.createSession(params)).use { session ->
            session.openWrite("ridecast", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Android fills in the result, so the intent must be mutable; it only reaches this app.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName), flags).intentSender)
        }
    }

    // ---- the display ----

    fun updateBoard(context: Context) {
        val app = context.applicationContext
        val release = _state.value.latest ?: return
        val image = release.firmware ?: return
        val signature = release.signature ?: return
        work("Downloading the display's firmware") {
            val bin = File(app.cacheDir, "firmware.bin")
            val sig = File(app.cacheDir, "firmware.sig")
            withContext(Dispatchers.IO) {
                try {
                    download(signature, sig)
                    download(image, bin, ::progress)
                    _state.update { it.copy(work = "Sending it to the display", progress = 0f) }
                    AaSession.esp.sendFirmware(bin.readBytes(), sig.readBytes(), ::progress)
                } finally {
                    bin.delete()
                    sig.delete()
                }
            }
            LogBook.app("[UPDATE] display accepted ${release.version}")
            "Sent. The display restarts and reconnects by itself in about 20 seconds."
        }
    }
}
