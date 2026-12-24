package ru.therapycopilot.hint.metrics

import ru.therapycopilot.hint.model.Approach

enum class AttemptOutcome {
    VALID,
    REFUSAL,
    ERROR,
    SAFETY,
}

data class AttemptRecord(
    val engineId: String,
    val modelId: String,
    val instructionVersion: String,
    val approach: Approach,
    val primary: Boolean,
    val outcome: AttemptOutcome,
    val latencyMs: Long,
)

data class MetricSlice(
    val engineId: String,
    val modelId: String,
    val approach: Approach,
    val attempts: Int,
    val valid: Int,
    val refusals: Int,
    val errors: Int,
    val safety: Int,
    val medianMs: Long?,
    val p95Ms: Long?,
)

object HintMetrics {
    fun summarize(records: List<AttemptRecord>): List<MetricSlice> {
        return records
            .filter { it.primary }
            .groupBy { Triple(it.engineId, it.modelId, it.approach) }
            .map { (key, group) ->
                val latencies = group.filter { it.outcome == AttemptOutcome.VALID }.map { it.latencyMs }.sorted()
                MetricSlice(
                    engineId = key.first,
                    modelId = key.second,
                    approach = key.third,
                    attempts = group.size,
                    valid = group.count { it.outcome == AttemptOutcome.VALID },
                    refusals = group.count { it.outcome == AttemptOutcome.REFUSAL },
                    errors = group.count { it.outcome == AttemptOutcome.ERROR },
                    safety = group.count { it.outcome == AttemptOutcome.SAFETY },
                    medianMs = percentile(latencies, 0.50),
                    p95Ms = percentile(latencies, 0.95),
                )
            }
            .sortedWith(compareBy({ it.engineId }, { it.modelId }, { it.approach.wire }))
    }

    fun percentile(sorted: List<Long>, fraction: Double): Long? {
        if (sorted.isEmpty()) return null
        if (sorted.size == 1) return sorted.first()
        val index = kotlin.math.ceil(fraction * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[index]
    }
}
