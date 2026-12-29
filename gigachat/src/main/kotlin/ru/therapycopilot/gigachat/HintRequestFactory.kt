package ru.therapycopilot.gigachat

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.HintLimits
import ru.therapycopilot.hint.model.InstructionText
import ru.therapycopilot.hint.model.TrainingGoals

@Serializable
data class UserPayload(
    val approach: String,
    val goal: String,
    val utterances: List<PayloadUtterance>,
    val previous_cues: List<String>,
)

@Serializable
data class PayloadUtterance(
    val role: String,
    val text: String,
)

@Serializable
data class ChatMessageDto(
    val role: String,
    val content: String,
)

@Serializable
data class ResponseFormatDto(
    val type: String,
    val schema: HintSchemaDto? = null,
    val strict: Boolean? = null,
)

@Serializable
data class HintSchemaDto(
    val type: String = "object",
    val properties: Map<String, SchemaPropertyDto>,
    val required: List<String>,
    val additionalProperties: Boolean = false,
)

@Serializable
data class SchemaPropertyDto(
    val type: String = "string",
    val enum: List<String>? = null,
)

@Serializable
data class ChatRequestDto(
    val model: String,
    val messages: List<ChatMessageDto>,
    val stream: Boolean = false,
    val n: Int = 1,
    val max_tokens: Int = 256,
    val response_format: ResponseFormatDto,
)

object HintRequestFactory {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    const val PLAIN_JSON_INSTRUCTION = "Верни один JSON-объект без Markdown"

    fun userContent(context: DialogueContext): String {
        val payload = UserPayload(
            approach = if (context.autoApproach) "AUTO" else context.approach.wire,
            goal = TrainingGoals.titleOf(context.goalId),
            utterances = context.utterances.takeLast(HintLimits.REQUEST_UTTERANCES).map {
                PayloadUtterance(it.role.wire, it.text)
            },
            previous_cues = context.previousCues.takeLast(HintLimits.REQUEST_PREVIOUS_CUES),
        )
        return json.encodeToString(payload)
    }

    fun systemContent(plainJson: Boolean): String {
        val base = InstructionText.SYSTEM
        return if (plainJson) "$base $PLAIN_JSON_INSTRUCTION." else base
    }

    fun chatBody(model: String, context: DialogueContext, plainJson: Boolean): String {
        val format = if (plainJson) {
            ResponseFormatDto(type = "text")
        } else {
            ResponseFormatDto(type = "json_schema", schema = hintSchema(), strict = true)
        }
        val request = ChatRequestDto(
            model = model,
            messages = listOf(
                ChatMessageDto("system", systemContent(plainJson)),
                ChatMessageDto("user", userContent(context)),
            ),
            response_format = format,
        )
        return json.encodeToString(request)
    }

    fun hintSchema(): HintSchemaDto = HintSchemaDto(
        properties = mapOf(
            "type" to SchemaPropertyDto(enum = listOf("question", "reflection", "silence", "clarify_role", "safety")),
            "approach" to SchemaPropertyDto(enum = listOf("ACT", "CBT", "MI")),
            "cue" to SchemaPropertyDto(),
            "phrase" to SchemaPropertyDto(),
            "basis" to SchemaPropertyDto(),
            "confidence" to SchemaPropertyDto(enum = listOf("high", "medium", "low")),
        ),
        required = listOf("type", "approach", "cue", "phrase", "basis", "confidence"),
    )

    fun describeOutgoing(context: DialogueContext, model: String): String = buildString {
        appendLine("Модель: $model")
        appendLine("Уйдёт подход, учебная цель из списка, до шести последних реплик с ролями и до двух прошлых меток.")
        appendLine("Не уйдут запись голоса, имена, идентификатор телефона и свободная заметка о цели.")
        appendLine("Цель: ${TrainingGoals.titleOf(context.goalId)}")
        appendLine("Реплик в запросе: ${context.utterances.takeLast(HintLimits.REQUEST_UTTERANCES).size}")
    }
}
