package ru.therapycopilot.speech

data class CalibrationTurn(
    val role: HeardRole,
    val text: String,
)

data class HeardSegment(
    val role: HeardRole,
    val text: String,
    val durationSeconds: Float,
    val latencyMs: Long,
    val similarity: Float? = null,
    val rawText: String = text,
    val rawRole: HeardRole = role,
    val correctionMs: Long? = null,
    val utteranceId: Int = 0,
)

data class CalibrationResult(
    val wordErrorRate: Double,
    val roleAccuracy: Double?,
    val medianLatencyMs: Long?,
    val maxLatencyMs: Long?,
    val scoredSegments: Int = 0,
    val unclearSegments: Int = 0,
)

object CalibrationScore {
    fun score(reference: List<CalibrationTurn>, heard: List<HeardSegment>): CalibrationResult {
        val referenceText = reference.joinToString(" ") { it.text }
        val hypothesis = heard.joinToString(" ") { it.text }
        val wer = WordErrorRate.rate(referenceText, hypothesis)
        val expected = expectedRoles(reference, heard)
        val scored = heard.indices.filter { index ->
            heard[index].durationSeconds >= 2f && expected[index] != null
        }
        val roleAccuracy = if (scored.isEmpty()) {
            null
        } else {
            val matches = scored.count { index -> heard[index].role == expected[index] }
            matches.toDouble() / scored.size
        }
        val latencies = heard.map { it.latencyMs }.sorted()
        return CalibrationResult(
            wordErrorRate = wer,
            roleAccuracy = roleAccuracy,
            medianLatencyMs = latencies.getOrNull(latencies.size / 2),
            maxLatencyMs = latencies.maxOrNull(),
            scoredSegments = scored.size,
            unclearSegments = scored.count { index -> heard[index].role == HeardRole.UNCLEAR },
        )
    }

    fun suggestThresholds(reference: List<CalibrationTurn>, heard: List<HeardSegment>): RoleThresholds? {
        val expected = expectedRoles(reference, heard)
        val specialist = ArrayList<Float>()
        val interlocutor = ArrayList<Float>()
        heard.forEachIndexed { index, segment ->
            val similarity = segment.similarity ?: return@forEachIndexed
            if (segment.durationSeconds < 2f) return@forEachIndexed
            when (expected[index]) {
                HeardRole.SPECIALIST -> specialist += similarity
                HeardRole.INTERLOCUTOR -> interlocutor += similarity
                else -> Unit
            }
        }
        return RoleClassifier.suggest(specialist, interlocutor)
    }

    internal fun expectedRoles(reference: List<CalibrationTurn>, heard: List<HeardSegment>): List<HeardRole?> {
        val refWords = ArrayList<Pair<String, HeardRole>>()
        for (turn in reference) {
            for (word in WordErrorRate.normalize(turn.text)) {
                refWords += word to turn.role
            }
        }
        val hypWords = ArrayList<Pair<String, Int>>()
        heard.forEachIndexed { index, segment ->
            for (word in WordErrorRate.normalize(segment.text)) {
                hypWords += word to index
            }
        }
        val votes = Array(heard.size) { IntArray(3) }
        if (refWords.isNotEmpty() && hypWords.isNotEmpty()) {
            align(refWords, hypWords, votes)
        }
        return votes.map { counts ->
            val best = counts.indices.maxBy { counts[it] }
            if (counts[best] == 0 || counts.count { it == counts[best] } > 1) {
                null
            } else {
                HeardRole.entries[best]
            }
        }
    }

    private fun align(
        refWords: List<Pair<String, HeardRole>>,
        hypWords: List<Pair<String, Int>>,
        votes: Array<IntArray>,
    ) {
        val rows = refWords.size
        val cols = hypWords.size
        val cost = Array(rows + 1) { IntArray(cols + 1) }
        for (i in 0..rows) cost[i][0] = i
        for (j in 0..cols) cost[0][j] = j
        for (i in 1..rows) {
            for (j in 1..cols) {
                val same = if (refWords[i - 1].first == hypWords[j - 1].first) 0 else 1
                cost[i][j] = minOf(
                    cost[i - 1][j] + 1,
                    cost[i][j - 1] + 1,
                    cost[i - 1][j - 1] + same,
                )
            }
        }
        var i = rows
        var j = cols
        while (i > 0 && j > 0) {
            val same = refWords[i - 1].first == hypWords[j - 1].first
            val diagonal = cost[i - 1][j - 1] + if (same) 0 else 1
            when {
                cost[i][j] == diagonal -> {
                    votes[hypWords[j - 1].second][refWords[i - 1].second.ordinal] += 1
                    i -= 1
                    j -= 1
                }
                cost[i][j] == cost[i - 1][j] + 1 -> i -= 1
                else -> j -= 1
            }
        }
    }
}
