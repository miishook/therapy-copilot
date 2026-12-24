package ru.therapycopilot.gigachat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.Confidence
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType

object HintResponseParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseCompletion(body: String): ParsedCompletion {
        val completion = try {
            json.decodeFromString<CompletionDto>(body)
        } catch (_: Exception) {
            return ParsedCompletion.Invalid("Ответ не является JSON")
        }
        val choice = completion.choices.firstOrNull() ?: return ParsedCompletion.Invalid("Пустой ответ")
        val reason = choice.finish_reason.orEmpty()
        if (reason == "blacklist") {
            return ParsedCompletion.Filtered
        }
        if (reason != "stop") {
            return ParsedCompletion.Invalid("Ответ не завершён")
        }
        val content = choice.message?.content?.trim().orEmpty()
        if (content.isEmpty()) {
            return ParsedCompletion.Invalid("Пустой текст ответа")
        }
        val hintJson = unwrap(content) ?: return ParsedCompletion.Invalid("Ответ не является одним JSON-объектом")
        val dto = try {
            json.decodeFromString<HintDto>(hintJson)
        } catch (_: Exception) {
            return ParsedCompletion.Invalid("JSON подсказки не разобран")
        }
        val hint = dto.toHint() ?: return ParsedCompletion.Invalid("Поля подсказки не совпали со схемой")
        return ParsedCompletion.HintBody(hint, completion.model)
    }

    private fun unwrap(content: String): String? {
        val trimmed = content.trim()
        if (trimmed.startsWith("```")) return null
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        return trimmed
    }

    @Serializable
    private data class CompletionDto(
        val choices: List<ChoiceDto> = emptyList(),
        val model: String? = null,
    )

    @Serializable
    private data class ChoiceDto(
        val finish_reason: String? = null,
        val message: MessageDto? = null,
    )

    @Serializable
    private data class MessageDto(
        val content: String? = null,
    )

    @Serializable
    private data class HintDto(
        val type: String,
        val approach: String,
        val cue: String,
        val phrase: String,
        val basis: String,
        val confidence: String,
    ) {
        fun toHint(): Hint? {
            val hintType = HintType.fromWire(type) ?: return null
            val hintApproach = Approach.fromWire(approach) ?: return null
            val hintConfidence = Confidence.fromWire(confidence) ?: return null
            return Hint(hintType, hintApproach, cue, phrase, basis, hintConfidence)
        }
    }
}

sealed class ParsedCompletion {
    data class HintBody(val hint: Hint, val model: String?) : ParsedCompletion()
    data object Filtered : ParsedCompletion()
    data class Invalid(val reason: String) : ParsedCompletion()
}
