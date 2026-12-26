package ru.therapycopilot.speech

object WordErrorRate {
    fun normalize(text: String): List<String> {
        val lowered = text.lowercase().replace('ё', 'е')
        val stripped = lowered.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        return stripped.split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    fun rate(reference: String, hypothesis: String): Double {
        val ref = normalize(reference)
        val hyp = normalize(hypothesis)
        if (ref.isEmpty()) return if (hyp.isEmpty()) 0.0 else 1.0
        return distance(ref, hyp).toDouble() / ref.size
    }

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
