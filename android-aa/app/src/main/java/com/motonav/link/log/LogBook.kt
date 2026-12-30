package com.motonav.link.log

import android.util.Log

/** The app's event log, written to logcat (tag "MotoNav"). */
object LogBook {
    fun app(text: String) {
        Log.i("MotoNav", text)
    }
}
