package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.app.FlavorSpeech

interface CloudSpeech {
    val available: Boolean
    val recognitionModels: List<String>

    /** Blocks the calling thread. Returns text and billed tokens, or throws with a safe message. */
    fun transcribe(wav: ByteArray): Pair<String, Int?>
    fun safetyLocked(): Boolean
    fun warning(): String
    fun recognitionModel(): String
    fun selectRecognitionModel(model: String)
    fun hintTokens(): Int
}

/** Process-wide access to Lab recognition. Offline returns an unavailable implementation. */
object CloudSpeechRuntime {
    const val BANNER = "Звук и текст отправляются провайдеру. Только ролевые тренировки"

    @Volatile
    private var instance: CloudSpeech? = null

    fun get(context: Context): CloudSpeech = instance ?: synchronized(this) {
        instance ?: FlavorSpeech(context.applicationContext).also { instance = it }
    }
}
