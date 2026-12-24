package ru.therapycopilot.hint.engine

import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint

enum class EngineKind(val id: String, val titleRu: String) {
    RULES("rules", "Базовые правила"),
    GIGACHAT("gigachat", "GigaChat"),
}

sealed class EngineOutcome {
    data class HintReady(val hint: Hint) : EngineOutcome()
    data class Rejected(val reason: String) : EngineOutcome()
    data class Failed(val reason: String) : EngineOutcome()
    data class Filtered(val reason: String) : EngineOutcome()
    data object Cancelled : EngineOutcome()
}

interface HintEngine {
    val kind: EngineKind
    val modelId: String

    suspend fun suggest(context: DialogueContext): EngineOutcome
}
