package com.motonav.link.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** The permission groups the app needs, each with the reason shown to the user. */
enum class Perm(val title: String, val why: String) {
    BLUETOOTH("Bluetooth", "Finds your display and carries its touch and button presses back to the phone."),
    WIFI("Nearby Wi-Fi", "Joins the display's own Wi-Fi network to send it the picture. Your normal internet is not touched."),
    NOTIFICATIONS("Notifications", "Shows when RideCast is running in the background, with a button to stop it.");

    val permissions: Array<String>
        get() = when (this) {
            BLUETOOTH -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION) // scanning on Android 10-11
            WIFI -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                arrayOf(Manifest.permission.POST_NOTIFICATIONS)
            else emptyArray()
        }

    /** Notifications can also be switched off in the settings, on any Android version. */
    fun granted(context: Context): Boolean =
        (this != NOTIFICATIONS || NotificationManagerCompat.from(context).areNotificationsEnabled()) && permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    companion object {
        fun missing(context: Context): List<Perm> = entries.filterNot { it.granted(context) }
    }
}
