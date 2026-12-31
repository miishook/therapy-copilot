package ru.therapycopilot.speech

/** Saved engine id. Yandex and an empty choice both start on local GigaAM. */
object EngineChoice {
    const val DEFAULT_ID = "gigaam"

    fun resolveId(saved: String?): String {
        if (saved == "yandex" || saved.isNullOrBlank()) return DEFAULT_ID
        return if (saved == "gigachat" || saved == "local" || saved == "gigaam") saved else DEFAULT_ID
    }
}
