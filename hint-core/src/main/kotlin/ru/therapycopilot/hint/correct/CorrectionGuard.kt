package ru.therapycopilot.hint.correct

import ru.therapycopilot.hint.text.TextNorm

object CorrectionGuard {
    const val MAX_WORD_CHANGE = 0.30

    fun accept(raw: String, corrected: String): Boolean {
        if (corrected.isBlank()) return raw.isBlank()
        val rawWords = words(raw)
        val correctedWords = words(corrected)
        if (rawWords.isEmpty()) return correctedWords.isEmpty()
        val changed = distance(rawWords, correctedWords)
        return changed.toDouble() / rawWords.size <= MAX_WORD_CHANGE
    }

    fun words(text: String): List<String> = TextNorm.normalize(text).split(" ").filter { it.isNotEmpty() }

    private fun distance(ref: List<String>, hyp: List<String>): Int {
        val prev = IntArray(hyp.size + 1) { it }
        val cur = IntArray(hyp.size + 1)
        for (i in 1..ref.size) {
            cur[0] = i
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            for (j in prev.indices) prev[j] = cur[j]
        }
        return prev[hyp.size]
    }
}
