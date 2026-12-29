package ru.therapycopilot.app

import android.content.Context
import ru.therapycopilot.app.hearing.CloudSpeech
import ru.therapycopilot.speech.CloudText

class FlavorSpeech(@Suppress("UNUSED_PARAMETER") context: Context) : CloudSpeech {
    override val available = false
    override val recognitionModels: List<String> = emptyList()
    override fun hasKey() = false
    override fun transcribe(wav: ByteArray, abandoned: () -> Boolean): CloudText = throw IllegalStateException("offline")
    override fun safetyLocked() = false
    override fun warning() = ""
}
