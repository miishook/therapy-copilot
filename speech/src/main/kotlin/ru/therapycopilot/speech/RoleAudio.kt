package ru.therapycopilot.speech

/** Voice print needs at least one second. A short reply is padded with nearby audio. */
object RoleAudio {
    const val MIN_SAMPLES = 24_000

    fun span(atSamples: Long, endSamples: Long, availableEnd: Long, minSamples: Int = MIN_SAMPLES): Pair<Long, Long> {
        val available = availableEnd.coerceAtLeast(0)
        var start = atSamples.coerceIn(0, available)
        var end = endSamples.coerceIn(start, available)
        if (end - start >= minSamples) return start to end
        val missing = minSamples - (end - start)
        val before = missing / 2
        start = (start - before).coerceAtLeast(0)
        end = (start + minSamples).coerceAtMost(available)
        start = (end - minSamples).coerceAtLeast(0)
        return start to end
    }

    fun cursorSpan(startMs: Long, endMs: Long, previousFinalMs: Long, cursorEndMs: Long): Pair<Long, Long> {
        if (endMs > startMs) return startMs to endMs
        val start = previousFinalMs.coerceAtLeast(0)
        val end = maxOf(cursorEndMs, start)
        return start to end
    }
}
