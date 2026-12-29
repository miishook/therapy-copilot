package ru.therapycopilot.app

import android.content.Context
import android.os.SystemClock
import ru.therapycopilot.gigachat.CloudLane
import ru.therapycopilot.gigachat.CloudSession
import ru.therapycopilot.gigachat.CorrectionRequestFactory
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
import ru.therapycopilot.hint.correct.CorrectionGuard
import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext

class FlavorCloud(context: Context) : CloudFacade {
    private val secrets = KeystoreSecretStore(context)
    private val session = CloudSession()
    private val gate = RequestGate()
    private val http = GigaChatHttp(GigaChatEndpoints(), 20_000)
    private val tokens = GigaChatTokenProvider(http, SystemEpochClock()) { secrets.readKey() }
    private val client = GigaChatClient(http, tokens)
    private val engine = GigaChatHintEngine(client, session, gate)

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
    }

    override fun forgetKey() {
        secrets.forget()
        tokens.clear()
        session.revokeConsent()
        gateInvalidate()
    }

    override fun grantConsent() {
        session.grantConsent()
    }

    override fun revokeConsent() {
        session.revokeConsent()
        gateInvalidate()
    }

    override fun selectModel(model: String) {
        session.selectedModel = model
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

    override fun describeRequest(context: DialogueContext): String =
        HintRequestFactory.describeOutgoing(context, session.selectedModel)

    override suspend fun correctUtterance(raw: String, role: String, previous: List<String>): CorrectionResult {
        if (!session.consentGranted || !secrets.hasKey()) {
            return CorrectionResult(raw, role, accepted = false, latencyMs = 0)
        }
        val started = SystemClock.elapsedRealtime()
        return try {
            val body = CorrectionRequestFactory.chatBody(session.selectedModel, raw, role, previous)
            val response = CloudLane.withLane {
                client.complete(body) { session.consentGranted }
            }
            val latency = SystemClock.elapsedRealtime() - started
            if (response.code !in 200..299) {
                return CorrectionResult(raw, role, accepted = false, latencyMs = latency)
            }
            val parsed = CorrectionRequestFactory.parse(response.body)
                ?: return CorrectionResult(raw, role, accepted = false, latencyMs = latency)
            val nextRole = parsed.role.takeIf { it == "specialist" || it == "interlocutor" || it == "unclear" } ?: role
            if (!CorrectionGuard.accept(raw, parsed.text)) {
                CorrectionResult(raw, role, accepted = false, latencyMs = latency)
            } else {
                CorrectionResult(parsed.text.trim(), nextRole, accepted = true, latencyMs = latency)
            }
        } catch (_: Exception) {
            CorrectionResult(raw, role, accepted = false, latencyMs = SystemClock.elapsedRealtime() - started)
        }
    }

    private fun gateInvalidate() {
        kotlinx.coroutines.runBlocking { gate.invalidate() }
    }
}
