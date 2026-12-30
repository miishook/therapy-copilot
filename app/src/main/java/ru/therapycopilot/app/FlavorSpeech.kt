package ru.therapycopilot.app

import android.content.Context
import kotlinx.coroutines.runBlocking
import ru.therapycopilot.app.hearing.CloudSpeech
import ru.therapycopilot.app.hearing.CloudSpeechRuntime
import ru.therapycopilot.gigachat.GigaChatClient
import ru.therapycopilot.gigachat.GigaChatEndpoints
import ru.therapycopilot.gigachat.GigaChatHttp
import ru.therapycopilot.gigachat.GigaChatRecognizer
import ru.therapycopilot.gigachat.GigaChatTokenProvider
import ru.therapycopilot.gigachat.SystemEpochClock
import ru.therapycopilot.speech.CloudText

class FlavorSpeech(context: Context) : CloudSpeech {
    private val keys = KeystoreSecretStore(context)
    private val http = GigaChatHttp(GigaChatEndpoints(), 10_000, lane = LabGigaChat.lane)
    private val tokens = GigaChatTokenProvider(http, SystemEpochClock()) { keys.readKey() }
    private val recognizer = GigaChatRecognizer(
        GigaChatClient(http, tokens),
        model = { CloudSpeechRuntime.state.value.model },
        hasKey = { keys.hasKey() },
        onTokens = CloudSpeechRuntime::addSpeechTokens,
    )

    init {
        LabGigaChat.onKeyChanged = { tokens.clear() }
        // The DeepSeek key from 0.4.3 is no longer used.
        val old = context.getSharedPreferences("deepseek_secret", Context.MODE_PRIVATE)
        if (old.all.isNotEmpty()) runCatching { KeystoreSecretStore(context, "deepseek").forget() }
    }

    override val available = true
    override val recognitionModels = GigaChatRecognizer.models

    override fun hasKey(): Boolean = keys.hasKey()

    override fun transcribe(wav: ByteArray, abandoned: () -> Boolean): CloudText =
        runBlocking { recognizer.transcribe(wav, abandoned) }

    override fun safetyLocked(): Boolean = LabGigaChat.sessions.any { it.safetyLocked }

    override fun warning(): String =
        if (recognizer.undeletedFiles > 0) "Не удалось удалить файл из хранилища GigaChat. Повторю при следующем запросе." else ""
}
