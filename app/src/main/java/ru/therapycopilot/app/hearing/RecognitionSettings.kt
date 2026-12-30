package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.app.KeystoreSecretStore
import ru.therapycopilot.salute.SaluteAuth

enum class RecognitionEngine(val id: String, val title: String) {
    SALUTE("salute", "SaluteSpeech"),
    GIGACHAT("gigachat", "GigaChat"),
    LOCAL("local", "Телефон"),
}

class RecognitionSettings(context: Context) {
    private val prefs = context.getSharedPreferences("recognition", Context.MODE_PRIVATE)
    val saluteKeys = KeystoreSecretStore(context, "salutespeech")

    fun engine(): RecognitionEngine {
        val saved = prefs.getString("engine", null)
        return RecognitionEngine.entries.firstOrNull { it.id == saved } ?: RecognitionEngine.SALUTE
    }

    fun setEngine(engine: RecognitionEngine) {
        prefs.edit().putString("engine", engine.id).apply()
    }

    fun scope(): String {
        val saved = prefs.getString("scope", SaluteAuth.SCOPES.first()) ?: SaluteAuth.SCOPES.first()
        return if (saved in SaluteAuth.SCOPES) saved else SaluteAuth.SCOPES.first()
    }

    fun setScope(scope: String) {
        if (scope in SaluteAuth.SCOPES) prefs.edit().putString("scope", scope).apply()
    }
}
