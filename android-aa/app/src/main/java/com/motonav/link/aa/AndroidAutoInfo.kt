// Written for RideCast. What is known about the phone's Android Auto app.
package com.motonav.link.aa

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

object AndroidAutoInfo {
    const val PACKAGE = "com.google.android.projection.gearhead"

    /** The version RideCast was built and tested with (the first number). Older ones may not answer the head unit handshake. */
    const val TESTED_MAJOR = 18

    /** The installed version name, or null if Android Auto is not installed. */
    fun version(context: Context): String? = try {
        context.packageManager.getPackageInfo(PACKAGE, 0).versionName ?: ""
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    fun major(version: String): Int? = version.substringBefore('.').toIntOrNull()

    /** True when the installed version is older than the one tested. */
    fun isOlderThanTested(version: String): Boolean {
        val m = major(version) ?: return false
        return m < TESTED_MAJOR
    }

    /** Opens Android Auto's page in the Play Store, where Update shows if there is one. */
    fun openPlayStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (e: Exception) {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
}
