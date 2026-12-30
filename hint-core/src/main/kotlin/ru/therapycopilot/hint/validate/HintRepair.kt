package ru.therapycopilot.hint.validate

import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.text.TextNorm

object HintRepair {
    private val informal = setOf(
        "ты", "тебя", "тебе", "тобой", "тобою",
        "твой", "твоя", "твое", "твои", "твоего", "твоей", "твоим", "твоих", "твою",
    )
    private val formalPronouns = setOf("вы", "вас", "вам", "вами")

    fun repair(hint: Hint, context: DialogueContext): Hint {
        if (hint.type == HintType.SILENCE || hint.type == HintType.CLARIFY_ROLE || hint.type == HintType.SAFETY) {
            return hint
        }
        return alignQuestion(alignBasis(hint, context))
    }

    fun alignBasis(hint: Hint, context: DialogueContext): Hint {
        if (hint.type == HintType.SILENCE || hint.type == HintType.CLARIFY_ROLE || hint.type == HintType.SAFETY) {
            return hint
        }
        val snapped = snapBasis(hint.basis, context.quotableTexts())
        if (snapped != null) {
            return if (snapped == hint.basis) hint else hint.copy(basis = snapped)
        }
        val fallback = context.quotableTexts().lastOrNull()?.trim().orEmpty()
        return if (fallback.isEmpty()) hint else hint.copy(basis = fallback)
    }

    fun alignQuestion(hint: Hint): Hint {
        if (hint.type != HintType.QUESTION) return hint
        val marks = TextNorm.questionMarks(hint.phrase)
        if (marks == 1) return hint
        val trimmed = hint.phrase.trim()
        if (trimmed.isEmpty()) return hint
        val repaired = if (marks == 0) {
            trimmed.trimEnd('.', '!', ' ', ';', ':') + "?"
        } else {
            trimmed.substringBefore('?').trim() + "?"
        }
        return if (repaired == hint.phrase) hint else hint.copy(phrase = repaired)
    }

    fun hasFormalAddress(phrase: String): Boolean {
        val words = TextNorm.normalize(phrase).split(" ").filter { it.isNotEmpty() }
        if (words.any { it in informal }) return false
        if (words.any { it in formalPronouns || it.startsWith("ваш") }) return true
        return words.any { word ->
            word.length >= 5 && (word.endsWith("ите") || word.endsWith("ете") || word.endsWith("йте") || word.endsWith("ьте"))
        }
    }

    fun snapBasis(basis: String, texts: List<String>): String? {
        val cleaned = basis.trim().trim('«', '»', '"', '“', '”', '\'')
        val needle = TextNorm.normalize(cleaned)
        if (needle.isEmpty()) return null
        for (text in texts) {
            val excerpt = excerpt(text, needle)
            if (excerpt != null) return excerpt
        }
        return null
    }

    private fun excerpt(text: String, needle: String): String? {
        val words = TextNorm.words(text)
        if (words.isEmpty()) return null
        val needleWords = TextNorm.words(needle)
        if (needleWords.isEmpty() || needleWords.size > words.size) return null
        for (start in 0..words.size - needleWords.size) {
            val window = words.subList(start, start + needleWords.size)
            if (window.map(TextNorm::normalize) == needleWords.map(TextNorm::normalize)) {
                return window.joinToString(" ")
            }
        }
        val normalized = TextNorm.normalize(text)
        return if (normalized.contains(needle)) cleanedFallback(text, needle) else null
    }

    private fun cleanedFallback(text: String, needle: String): String {
        val normalized = TextNorm.normalize(text)
        val index = normalized.indexOf(needle)
        if (index < 0) return needle
        return needle
    }
}
