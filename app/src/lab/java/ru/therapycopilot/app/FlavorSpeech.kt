package ru.therapycopilot.app

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import ru.therapycopilot.app.hearing.CloudSpeech
import ru.therapycopilot.app.hearing.CloudSpeechRuntime
import ru.therapycopilot.gigachat.CloudSession
import ru.therapycopilot.gigachat.DeepSeekRecognizer
import ru.therapycopilot.gigachat.GigaChatClient
import ru.therapycopilot.gigachat.GigaChatEndpoints
import ru.therapycopilot.gigachat.GigaChatHttp
import ru.therapycopilot.gigachat.GigaChatRecognizer
import ru.therapycopilot.gigachat.GigaChatTokenProvider
import ru.therapycopilot.gigachat.SystemEpochClock
import ru.therapycopilot.speech.RecognitionMode
import java.util.concurrent.CopyOnWriteArrayList

/** One GigaChat key allows one request at a time, shared by hints and recognition. */
object LabGigaChat {
    val lane = Mutex()
    val sessions = CopyOnWriteArrayList<CloudSession>()

    @Volatile
    var onKeyChanged: () -> Unit = {}

    fun keyChanged() {
        onKeyChanged()
        CloudSpeechRuntime.keysChanged()
    }
}

class FlavorSpeech(context: Context) : CloudSpeech {
    private val gigaKeys = KeystoreSecretStore(context)
    private val deepSeekKeys = KeystoreSecretStore(context, "deepseek")
    private val http = GigaChatHttp(GigaChatEndpoints(), 15_000, lane = LabGigaChat.lane)
    private val tokens = GigaChatTokenProvider(http, SystemEpochClock()) { gigaKeys.readKey() }
    private val giga = GigaChatRecognizer(GigaChatClient(http, tokens)) { CloudSpeechRuntime.state.value.gigaModel }
    private val deepSeek = DeepSeekRecognizer({ deepSeekKeys.readKey() })

    init {
        LabGigaChat.onKeyChanged = { tokens.clear() }
    }

    override val available = true
    override val gigaModels = GigaChatRecognizer.models

    override fun hasKey(mode: RecognitionMode): Boolean = when (mode) {
        RecognitionMode.PHONE -> true
        RecognitionMode.GIGACHAT -> gigaKeys.hasKey()
        RecognitionMode.DEEPSEEK -> deepSeekKeys.hasKey()
    }

    override fun saveDeepSeekKey(key: String, persistEncrypted: Boolean) {
        deepSeekKeys.writeKey(key.trim(), persistEncrypted)
        CloudSpeechRuntime.keysChanged()
    }

    override fun forgetDeepSeekKey() {
        deepSeekKeys.forget()
        CloudSpeechRuntime.keysChanged()
    }

    override fun safetyLocked(): Boolean = LabGigaChat.sessions.any { it.safetyLocked }

    override fun warning(): String =
        if (giga.undeletedFiles > 0) "Не удалось удалить файл из хранилища GigaChat. Повторю при следующем запросе." else ""

    override suspend fun transcribe(mode: RecognitionMode, wav: ByteArray, cancelled: () -> Boolean): String =
        when (mode) {
            RecognitionMode.GIGACHAT -> giga.transcribe(wav, cancelled)
            RecognitionMode.DEEPSEEK -> deepSeek.transcribe(wav)
            RecognitionMode.PHONE -> error("phone")
        }
}
