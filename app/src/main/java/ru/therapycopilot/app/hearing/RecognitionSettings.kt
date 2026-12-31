package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.app.KeystoreSecretStore

enum class RecognitionEngine(val id: String, val title: String) {
    GIGAAM("gigaam", "GigaAM — локальное распознавание"),
    GIGACHAT("gigachat", "GigaChat"),
    LOCAL("local", "Телефон"),
}


class RecognitionSettings(context: Context) {
    private val prefs = context.getSharedPreferences("recognition", Context.MODE_PRIVATE)
    val yandexKeys = KeystoreSecretStore(context, "yandex_speechkit")

    fun engine(): RecognitionEngine {
        val saved = prefs.getString("engine", null)
        val chosen = ru.therapycopilot.speech.EngineChoice.resolveId(saved)
        val engine = RecognitionEngine.entries.firstOrNull { it.id == chosen } ?: RecognitionEngine.GIGAAM
        if (saved == "yandex") setEngine(engine)
        return engine
    }

    fun setEngine(engine: RecognitionEngine) {
        prefs.edit().putString("engine", engine.id).apply()
    }

    fun roleAnalysis(): Boolean = prefs.getBoolean("role_analysis", true)

    fun setRoleAnalysis(enabled: Boolean) {
        prefs.edit().putBoolean("role_analysis", enabled).apply()
    }

    fun roleConsent(): Boolean = prefs.getBoolean("role_consent", false)

    fun setRoleConsent(granted: Boolean) {
        prefs.edit().putBoolean("role_consent", granted).apply()
    }

    fun localReserve(): Boolean = prefs.getBoolean("local_reserve", false)

    fun setLocalReserve(enabled: Boolean) {
        prefs.edit().putBoolean("local_reserve", enabled).apply()
    }
}
