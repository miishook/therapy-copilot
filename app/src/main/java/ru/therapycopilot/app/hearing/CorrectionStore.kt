package ru.therapycopilot.app.hearing

import android.content.Context

class CorrectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("transcript_correction", Context.MODE_PRIVATE)

    fun enabled(): Boolean = prefs.getBoolean(KEY, false)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY, enabled).apply()
    }

    companion object {
        private const val KEY = "enabled"
    }
}
