package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.app.KeystoreSecretStore

enum class RecognitionEngine(val id: String, val title: String) {
    YANDEX("yandex", "Yandex SpeechKit"),
    GIGACHAT("gigachat", "GigaChat"),
    LOCAL("local", "Телефон"),
}

class RecognitionSettings(context: Context) {
    private val prefs = context.getSharedPreferences("recognition", Context.MODE_PRIVATE)
    val yandexKeys = KeystoreSecretStore(context, "yandex_speechkit")

    fun engine(): RecognitionEngine {
        val saved = prefs.getString("engine", null)
        return RecognitionEngine.entries.firstOrNull { it.id == saved } ?: RecognitionEngine.YANDEX
    }

    fun setEngine(engine: RecognitionEngine) {
        prefs.edit().putString("engine", engine.id).apply()
    }

    fun localReserve(): Boolean = prefs.getBoolean("local_reserve", false)

    fun setLocalReserve(enabled: Boolean) {
        prefs.edit().putBoolean("local_reserve", enabled).apply()
    }
}
