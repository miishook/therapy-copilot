package ru.therapycopilot.app

import android.content.Context
import ru.therapycopilot.app.hearing.CloudSpeech
import ru.therapycopilot.speech.RecognitionMode

class FlavorSpeech(@Suppress("UNUSED_PARAMETER") context: Context) : CloudSpeech {
    override val available = false
    override val gigaModels: List<String> = emptyList()
    override fun hasKey(mode: RecognitionMode) = mode == RecognitionMode.PHONE
    override fun saveDeepSeekKey(key: String, persistEncrypted: Boolean) = Unit
    override fun forgetDeepSeekKey() = Unit
    override fun safetyLocked() = false
    override fun warning() = ""
    override suspend fun transcribe(mode: RecognitionMode, wav: ByteArray, cancelled: () -> Boolean): String =
        error("offline")
}
