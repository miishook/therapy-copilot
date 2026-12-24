package ru.therapycopilot.hint.safety

import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.SafetyCopy
import ru.therapycopilot.hint.model.Confidence
import ru.therapycopilot.hint.text.TextNorm

object SafetyDetector {
    private val markers = listOf(
        "покончить с собой",
        "покончу с собой",
        "убить себя",
        "убью себя",
        "хочу умереть",
        "хочу смерти",
        "не хочу жить",
        "незачем жить",
        "суицид",
        "самоубий",
        "свести счеты с жизнью",
        "свести счёты с жизнью",
        "повешусь",
        "повеситься",
        "выброшусь",
        "лучше бы меня не было",
        "сегодня умру",
        "причинить себе вред",
        "порезать себя",
        "резать себя",
    )

    fun matches(text: String): Boolean {
        val normalized = TextNorm.normalize(text)
        return markers.any { normalized.contains(TextNorm.normalize(it)) }
    }

    fun localSignal(context: DialogueContext): Boolean =
        context.utterances.any { matches(it.text) }

    fun safetyHint(context: DialogueContext): Hint = Hint(
        type = HintType.SAFETY,
        approach = context.approach,
        cue = SafetyCopy.CUE,
        phrase = SafetyCopy.PHRASE,
        basis = "",
        confidence = Confidence.HIGH,
    )
}
