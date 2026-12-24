package ru.therapycopilot.hint.validate

import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintLimits
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.SafetyCopy
import ru.therapycopilot.hint.text.TextNorm

data class ValidationResult(
    val accepted: Boolean,
    val reasons: List<String>,
) {
    companion object {
        fun ok() = ValidationResult(true, emptyList())
        fun fail(vararg reasons: String) = ValidationResult(false, reasons.toList())
    }
}

class HintValidator {
    private val banned = listOf(
        "вам нужно",
        "вы должны",
        "попробуйте",
        "вам следует",
        "я рекомендую",
        "рекомендую вам",
        "вам надо",
        "обязательно сделайте",
        "это не так",
        "не волнуйтесь",
        "все будет хорошо",
        "всё будет хорошо",
        "у вас депрессия",
        "у вас тревожное расстройство",
        "диагноз",
        "сердце здорово",
        "вы некомпетентны",
    )

    fun validate(hint: Hint, context: DialogueContext): ValidationResult {
        if (hint.type == HintType.SAFETY) {
            return if (hint.cue == SafetyCopy.CUE && hint.phrase == SafetyCopy.PHRASE) {
                ValidationResult.ok()
            } else {
                ValidationResult.fail("Сигнал безопасности должен использовать только локальный текст")
            }
        }

        if (hint.type == HintType.SILENCE || hint.type == HintType.CLARIFY_ROLE) {
            val emptyOk = hint.cue.isBlank() && hint.phrase.isBlank() && hint.basis.isBlank()
            return if (emptyOk) ValidationResult.ok() else ValidationResult.fail("Для тишины и уточнения роли поля cue, phrase и basis должны быть пустыми")
        }

        val reasons = mutableListOf<String>()
        val cueWords = TextNorm.wordCount(hint.cue)
        if (cueWords !in HintLimits.CUE_MIN_WORDS..HintLimits.CUE_MAX_WORDS) {
            reasons += "Метка должна содержать от 2 до 5 слов"
        }
        val phraseWords = TextNorm.wordCount(hint.phrase)
        if (phraseWords == 0 || phraseWords > HintLimits.PHRASE_MAX_WORDS) {
            reasons += "Полная фраза должна быть не длиннее 14 слов"
        }
        if (!hint.phrase.contains("вы", ignoreCase = true) && !hint.phrase.contains("вас", ignoreCase = true) &&
            !hint.phrase.contains("вам", ignoreCase = true) && !hint.phrase.contains("ваш", ignoreCase = true)
        ) {
            reasons += "В полной фразе нужно обращение на «вы»"
        }
        if (hint.basis.isBlank() || context.interlocutorTexts().none { it.contains(hint.basis) }) {
            reasons += "basis должен быть дословной цитатой из реплик собеседника"
        }
        if (repeatsKnown(hint, context)) {
            reasons += "Подсказка повторяет уже предложенный ход или вопрос специалиста"
        }
        val combined = TextNorm.normalize(hint.cue + " " + hint.phrase)
        if (banned.any { combined.contains(TextNorm.normalize(it)) }) {
            reasons += "В подсказке есть совет, оценка, спор или медицинское заверение"
        }
        if (hint.type == HintType.QUESTION && TextNorm.questionMarks(hint.phrase) != 1) {
            reasons += "В вопросе должен быть ровно один вопросительный знак"
        }
        if (hint.approach != context.approach) {
            reasons += "Подход подсказки должен совпадать с выбранным подходом"
        }
        return if (reasons.isEmpty()) ValidationResult.ok() else ValidationResult(false, reasons)
    }

    private fun repeatsKnown(hint: Hint, context: DialogueContext): Boolean {
        val phrase = TextNorm.normalize(hint.phrase)
        val cue = TextNorm.normalize(hint.cue)
        if (phrase.isEmpty()) return false
        val previous = (context.previousPhrases + context.previousCues).map(TextNorm::normalize)
        if (previous.any { it.isNotEmpty() && (it == phrase || it == cue) }) return true
        return context.specialistTexts().any { specialist ->
            val normalized = TextNorm.normalize(specialist)
            normalized.isNotEmpty() && (normalized == phrase || phrase.contains(normalized) && normalized.length > 12)
        }
    }
}
