package ru.therapycopilot.app

import android.content.Context
import ru.therapycopilot.app.hearing.CloudSpeech

class FlavorSpeech(@Suppress("UNUSED_PARAMETER") context: Context) : CloudSpeech {
    override val available = false
    override val recognitionModels: List<String> = emptyList()
    override fun transcribe(wav: ByteArray): Pair<String, Int?> = throw IllegalStateException("offline")
    override fun safetyLocked() = false
    override fun warning() = ""
    override fun recognitionModel() = ""
    override fun selectRecognitionModel(model: String) = Unit
    override fun hintTokens() = 0
}
