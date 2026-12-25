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
)

data class CalibrationResult(
    val wordErrorRate: Double,
    val roleAccuracy: Double?,
    val medianLatencyMs: Long?,
    val maxLatencyMs: Long?,
)

object CalibrationScore {
    fun score(reference: List<CalibrationTurn>, heard: List<HeardSegment>): CalibrationResult {
        val referenceText = reference.joinToString(" ") { it.text }
        val hypothesis = heard.joinToString(" ") { it.text }
        val wer = WordErrorRate.rate(referenceText, hypothesis)
        val comparable = heard.filter { it.durationSeconds >= 2f }
        val roleAccuracy = if (comparable.isEmpty() || reference.isEmpty()) {
            null
        } else {
            val aligned = minOf(comparable.size, reference.size)
            val matches = (0 until aligned).count { comparable[it].role == reference[it].role }
            matches.toDouble() / comparable.size
        }
        val latencies = heard.map { it.latencyMs }.sorted()
        return CalibrationResult(
            wordErrorRate = wer,
            roleAccuracy = roleAccuracy,
            medianLatencyMs = latencies.getOrNull(latencies.size / 2),
            maxLatencyMs = latencies.maxOrNull(),
        )
    }
}
