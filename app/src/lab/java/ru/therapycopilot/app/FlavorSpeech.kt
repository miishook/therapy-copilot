package ru.therapycopilot.app

import android.content.Context
import kotlinx.coroutines.runBlocking
import ru.therapycopilot.app.hearing.CloudSpeech
import ru.therapycopilot.gigachat.GigaChatClient
import ru.therapycopilot.gigachat.GigaChatEndpoints
import ru.therapycopilot.gigachat.GigaChatHttp
import ru.therapycopilot.gigachat.GigaChatRecognizer
import ru.therapycopilot.gigachat.GigaChatTokenProvider
import ru.therapycopilot.gigachat.SystemEpochClock

class FlavorSpeech(context: Context) : CloudSpeech {
    private val keys = KeystoreSecretStore(context)

    // Upload and chat are held to 10 seconds by the recognizer; file deletion gets its own time.
    private val http = GigaChatHttp(GigaChatEndpoints(), 12_000, lane = LabGigaChat.lane)
    private val tokens = GigaChatTokenProvider(http, SystemEpochClock()) { keys.readKey() }
    private val recognizer = GigaChatRecognizer(GigaChatClient(http, tokens), { recognitionModel() }, { keys.hasKey() })

    init {
        LabGigaChat.onKeyChanged = { tokens.clear() }
    }

    override val available = true
    override val recognitionModels = GigaChatRecognizer.models

    @Volatile
    private var model = recognitionModels.first()

    override fun transcribe(wav: ByteArray): Pair<String, Int?> {
        val answer = runBlocking { recognizer.transcribe(wav) }
        return answer.text to answer.tokens
    }

    override fun safetyLocked(): Boolean = LabGigaChat.sessions.any { it.safetyLocked }

    override fun warning(): String =
        if (recognizer.undeletedFiles > 0) "Не удалось удалить файл из хранилища GigaChat. Повторю при следующем запросе." else ""

    override fun recognitionModel(): String = model

    override fun selectRecognitionModel(model: String) {
        if (model in recognitionModels) this.model = model
    }

    override fun hintTokens(): Int = LabGigaChat.hintTokens.value
}
