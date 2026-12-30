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

    /** Word alignment: pairs of reference and hypothesis indexes. Null means an insertion or a deletion. */
    fun align(reference: String, hypothesis: String): List<Pair<Int?, Int?>> {
        val ref = normalize(reference)
        val hyp = normalize(hypothesis)
        val cost = Array(ref.size + 1) { IntArray(hyp.size + 1) }
        for (i in 1..ref.size) cost[i][0] = i
        for (j in 1..hyp.size) cost[0][j] = j
        for (i in 1..ref.size) {
            for (j in 1..hyp.size) {
                val sub = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                cost[i][j] = minOf(cost[i - 1][j] + 1, cost[i][j - 1] + 1, cost[i - 1][j - 1] + sub)
            }
        }
        val steps = ArrayList<Pair<Int?, Int?>>()
        var i = ref.size
        var j = hyp.size
        while (i > 0 || j > 0) {
            when {
                i > 0 && j > 0 && cost[i][j] == cost[i - 1][j - 1] + if (ref[i - 1] == hyp[j - 1]) 0 else 1 -> {
                    steps += (i - 1) to (j - 1)
                    i--
                    j--
                }
                j > 0 && (i == 0 || cost[i][j] == cost[i][j - 1] + 1) -> {
                    steps += null to (j - 1)
                    j--
                }
                else -> {
                    steps += (i - 1) to null
                    i--
                }
            }
        }
        steps.reverse()
        return steps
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
