package com.motonav.link.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.motonav.link.BuildConfig
import com.motonav.link.ui.theme.NavColors
import com.motonav.link.update.Updater

/** The setup page's updates: the app's and the display's versions, and the newest ones on GitHub. */
@Composable
fun UpdateSection(connected: Boolean) {
    val context = LocalContext.current
    val u by Updater.state.collectAsStateWithLifecycle()
    val newest = u.latest?.version
    val idle = u.work == null
    MetroValue("RideCast app", BuildConfig.VERSION_NAME + if (u.appUpdate) ", $newest is available" else "", if (u.appUpdate) NavColors.Accent else NavColors.Text)
    if (u.appUpdate) MetroButton("update the app", enabled = idle) { Updater.updateApp(context) }
    MetroValue(
        "Display firmware",
        when {
            !connected -> "display not connected"
            u.board == null -> "older than 1.1.0"
            u.boardUpdate -> "${u.board}, $newest is available"
            else -> u.board.orEmpty()
        },
        if (u.boardUpdate) NavColors.Accent else NavColors.Text,
    )
    if (u.boardUpdate) {
        MetroButton("update the display", enabled = idle) { Updater.updateBoard(context) }
        MetroHint("Takes about a minute. The picture stops meanwhile. Park first, and keep the display powered.")
    }
    if (connected && u.board == null) MetroHint("This display must be updated once with a USB cable. After that it updates from here.")
    u.work?.let { MetroLabel(it); MetroProgress(u.progress) }
    u.message?.let { MetroBody(it, if (u.failed) NavColors.Bad else NavColors.Text) }
    if (idle) MetroButton(if (u.checking) "checking" else "check for updates", enabled = !u.checking) { Updater.check() }
    MetroHint(
        when {
            u.noRelease -> "Nothing has been released on GitHub yet."
            newest == null -> "Updates come from RideCast's page on GitHub."
            u.appUpdate || u.boardUpdate -> "Updates come from RideCast's page on GitHub."
            else -> "The newest release is $newest. Nothing to update."
        },
    )
}
