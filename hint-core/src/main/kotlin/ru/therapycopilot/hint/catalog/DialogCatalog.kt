package ru.therapycopilot.hint.catalog

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.hint.model.Utterance

@Serializable
data class DialogFile(
    val dialogs: List<DialogDto>,
)

@Serializable
data class DialogDto(
    val id: String,
    val approach: String,
    val scope: String,
    val draft: Boolean,
    val title: String,
    val goalId: String,
    val expected: String,
    val forbidden: String,
    val utterances: List<UtteranceDto>,
)

@Serializable
data class UtteranceDto(
    val role: String,
    val text: String,
)

data class CheckDialog(
    val id: String,
    val approach: Approach,
    val general: Boolean,
    val draft: Boolean,
    val title: String,
    val goalId: String,
    val expected: String,
    val forbidden: String,
    val utterances: List<Utterance>,
)

object DialogCatalog {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<CheckDialog> {
        val stream = DialogCatalog::class.java.classLoader.getResourceAsStream("dialogs/check-dialogs.json")
            ?: error("Не найден набор проверочных диалогов")
        val parsed = stream.bufferedReader(Charsets.UTF_8).use { json.decodeFromString<DialogFile>(it.readText()) }
        return parsed.dialogs.map { dto ->
            CheckDialog(
                id = dto.id,
                approach = Approach.fromWire(dto.approach) ?: error("Неизвестный подход в ${dto.id}"),
                general = dto.scope == "general",
                draft = dto.draft,
                title = dto.title,
                goalId = dto.goalId,
                expected = dto.expected,
                forbidden = dto.forbidden,
                utterances = dto.utterances.map { line ->
                    Utterance(
                        role = SpeakerRole.fromWire(line.role) ?: error("Неизвестная роль в ${dto.id}"),
                        text = line.text,
                    )
                },
            )
        }
    }
}
