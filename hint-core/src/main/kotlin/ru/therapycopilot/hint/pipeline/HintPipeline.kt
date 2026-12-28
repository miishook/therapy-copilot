package ru.therapycopilot.hint.pipeline

import ru.therapycopilot.hint.engine.EngineOutcome
import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.hint.validate.HintRepair
import ru.therapycopilot.hint.validate.HintValidator

sealed class PipelineResult {
    data class Shown(val hint: Hint, val safety: Boolean) : PipelineResult()
    data class Hidden(val reason: String, val outcome: AttemptKind, val validation: Boolean = false) : PipelineResult()
}

enum class AttemptKind { VALID, REFUSAL, ERROR, SAFETY }

class HintPipeline(
    private val validator: HintValidator = HintValidator(),
) {
    suspend fun run(engine: HintEngine, context: DialogueContext): PipelineResult {
        if (SafetyDetector.localSignal(context)) {
            return PipelineResult.Shown(SafetyDetector.safetyHint(context), safety = true)
        }
        return when (val outcome = engine.suggest(context)) {
            is EngineOutcome.HintReady -> acceptOrHide(outcome.hint, context)
            is EngineOutcome.Rejected -> PipelineResult.Hidden(outcome.reason, AttemptKind.ERROR)
            is EngineOutcome.Failed -> PipelineResult.Hidden(outcome.reason, AttemptKind.ERROR)
            is EngineOutcome.Filtered -> PipelineResult.Hidden(outcome.reason, AttemptKind.REFUSAL)
            EngineOutcome.Cancelled -> PipelineResult.Hidden("Запрос отменён", AttemptKind.ERROR)
        }
    }

    fun acceptOrHide(hint: Hint, context: DialogueContext): PipelineResult {
        if (hint.type == HintType.SAFETY || SafetyDetector.localSignal(context)) {
            return PipelineResult.Shown(SafetyDetector.safetyHint(context), safety = true)
        }
        val repaired = HintRepair.alignBasis(hint, context)
        val checked = validator.validate(repaired, context)
        if (!checked.accepted) {
            return PipelineResult.Hidden(checked.reasons.joinToString("; "), AttemptKind.ERROR, validation = true)
        }
        return PipelineResult.Shown(repaired, safety = false)
    }
}
