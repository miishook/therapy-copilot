package ru.therapycopilot.app

import android.content.Context
import ru.therapycopilot.gigachat.CloudSession
import ru.therapycopilot.gigachat.GigaChatClient
import ru.therapycopilot.gigachat.GigaChatEndpoints
import ru.therapycopilot.gigachat.GigaChatHintEngine
import ru.therapycopilot.gigachat.GigaChatHttp
import ru.therapycopilot.gigachat.GigaChatModels
import ru.therapycopilot.gigachat.GigaChatTokenProvider
import ru.therapycopilot.gigachat.HintRequestFactory
import ru.therapycopilot.gigachat.RequestGate
import ru.therapycopilot.gigachat.SystemEpochClock
import ru.therapycopilot.gigachat.userMessage
import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext

class FlavorCloud(context: Context) : CloudFacade {
    private val secrets = KeystoreSecretStore(context)
    private val session = CloudSession()
    private val gate = RequestGate()
    private val http = GigaChatHttp(GigaChatEndpoints(), 20_000, lane = LabGigaChat.lane)
    private val tokens = GigaChatTokenProvider(http, SystemEpochClock()) { secrets.readKey() }
    private val client = GigaChatClient(http, tokens)
    private val engine = GigaChatHintEngine(client, session, gate, ru.therapycopilot.app.hearing.CloudSpeechRuntime::addHintTokens)

    init {
        session.selectedModel = LabGigaChat.sessions.firstOrNull()?.selectedModel ?: GigaChatModels.DEFAULT
        LabGigaChat.sessions += session
    }

    override val models: List<String> = GigaChatModels.selectable

    override fun status(): CloudStatus = CloudStatus(
        available = true,
        hasKey = secrets.hasKey(),
        consentGranted = session.consentGranted,
        model = session.selectedModel,
        plainJsonMode = session.plainJsonMode,
        bannerVisible = session.consentGranted,
    )

    override fun saveKey(key: String, persistEncrypted: Boolean) {
        secrets.writeKey(key.trim(), persistEncrypted)
        tokens.clear()
        LabGigaChat.keyChanged()
    }

    override fun forgetKey() {
        secrets.forget()
        tokens.clear()
        session.revokeConsent()
        gateInvalidate()
        LabGigaChat.keyChanged()
    }

    override fun grantConsent() {
        session.grantConsent()
    }

    override fun revokeConsent() {
        session.revokeConsent()
        gateInvalidate()
    }

    override fun selectModel(model: String) {
        LabGigaChat.sessions.forEach { it.selectedModel = model }
    }

    override fun setPlainJsonMode(enabled: Boolean) {
        session.plainJsonMode = enabled
    }

    override fun resetSafetyLock() {
        session.resetSafety()
    }

    override suspend fun checkConnection(): String {
        return try {
            val models = client.listModels()
            val ids = models.joinToString { it.id }
            val selected = session.selectedModel
            val present = models.any { it.id == selected || it.id.startsWith("$selected:") }
            if (!present) {
                "Подключение есть, но модели $selected нет в списке. Выберите другую явно. Доступны: $ids"
            } else {
                "Подключение успешно. Выбрана модель $selected."
            }
        } catch (error: Exception) {
            userMessage(error)
        }
    }

    override fun engineOrNull(): HintEngine? = if (session.consentGranted && secrets.hasKey()) engine else null

    override suspend fun <T> backgroundHint(block: suspend () -> T): T? = try {
        ru.therapycopilot.gigachat.CloudLane.background(block)
    } catch (_: ru.therapycopilot.gigachat.HintPreempted) {
        null
    }

    override fun describeRequest(context: DialogueContext): String =
        HintRequestFactory.describeOutgoing(context, session.selectedModel)

    private fun gateInvalidate() {
        kotlinx.coroutines.runBlocking { gate.invalidate() }
    }
}
