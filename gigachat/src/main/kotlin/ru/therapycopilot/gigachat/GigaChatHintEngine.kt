package ru.therapycopilot.gigachat

import ru.therapycopilot.hint.engine.EngineKind
import ru.therapycopilot.hint.engine.EngineOutcome
import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.safety.SafetyDetector

class GigaChatHintEngine(
    private val client: GigaChatClient,
    private val session: CloudSession,
    private val gate: RequestGate,
    private val onTokens: (Int) -> Unit = {},
) : HintEngine {
    override val kind: EngineKind = EngineKind.GIGACHAT
    override val modelId: String
        get() = session.selectedModel

    override suspend fun suggest(context: DialogueContext): EngineOutcome {
        if (SafetyDetector.localSignal(context) || session.safetyLocked) {
            session.lockSafety()
            return EngineOutcome.HintReady(SafetyDetector.safetyHint(context))
        }
        if (!session.consentGranted) {
            return EngineOutcome.Failed("Нет согласия на отправку текста в GigaChat")
        }
        val token = gate.begin(context) ?: return EngineOutcome.Failed("Такой запрос уже выполняется")
        return try {
            val body = HintRequestFactory.chatBody(session.selectedModel, context, session.plainJsonMode)
            val response = client.complete(body) { gate.isCurrent(token) && session.consentGranted }
            if (!gate.isCurrent(token) || !session.consentGranted) {
                return EngineOutcome.Cancelled
            }
            if (GigaChatClient.looksLikeSchemaError(response) && !session.plainJsonMode) {
                return EngineOutcome.Failed(userMessage(GigaChatException.SchemaUnsupported("schema")))
            }
            if (response.code !in 200..299) {
                return EngineOutcome.Failed(userMessage(GigaChatClient.mapError(response)))
            }
            usageTokens(response.body)?.let(onTokens)
            when (val parsed = HintResponseParser.parseCompletion(response.body)) {
                ParsedCompletion.Filtered -> EngineOutcome.Filtered("Ответ остановлен фильтром")
                is ParsedCompletion.Invalid -> EngineOutcome.Rejected(parsed.reason)
                is ParsedCompletion.HintBody -> {
                    if (parsed.hint.type == HintType.SAFETY) {
                        session.lockSafety()
                        EngineOutcome.HintReady(SafetyDetector.safetyHint(context))
                    } else {
                        EngineOutcome.HintReady(parsed.hint)
                    }
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: GigaChatException) {
            if (!gate.isCurrent(token)) EngineOutcome.Cancelled else EngineOutcome.Failed(userMessage(error))
        } finally {
            gate.finish(token)
        }
    }
}

internal fun usageTokens(body: String): Int? = try {
    kotlinx.serialization.json.Json.parseToJsonElement(body).let { it as kotlinx.serialization.json.JsonObject }["usage"]
        ?.let { it as kotlinx.serialization.json.JsonObject }?.get("total_tokens")
        ?.let { (it as kotlinx.serialization.json.JsonPrimitive).content.toIntOrNull() }
} catch (_: Exception) {
    null
}
