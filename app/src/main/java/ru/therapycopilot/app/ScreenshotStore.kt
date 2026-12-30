package ru.therapycopilot.app

import android.content.Context

class ScreenshotStore(context: Context) {
    private val prefs = context.getSharedPreferences("screen_capture", Context.MODE_PRIVATE)

    fun allowed(): Boolean = prefs.getBoolean(KEY, false)

    fun setAllowed(allowed: Boolean) {
        prefs.edit().putBoolean(KEY, allowed).apply()
    }

    companion object {
        private const val KEY = "allowed"
    }
}
