package ru.therapycopilot.audio

class LatencyStats {
    private val samples = ArrayList<Long>()

    fun add(latencyMs: Long) {
        if (latencyMs >= 0) samples += latencyMs
    }

    fun count(): Int = samples.size

    fun last(): Long? = samples.lastOrNull()

    fun median(): Long? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2
        }
    }

    fun clear() {
        samples.clear()
    }
}
