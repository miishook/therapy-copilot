package ru.therapycopilot.speech

/** When a live session portion is long enough to save and transcribe. */
object SessionPortion {
    const val MIN_SAMPLES = 2 * 16_000
    const val MAX_SAMPLES = 8 * 16_000
    const val SILENCE_SAMPLES = 16_000 * 6 / 10
    const val QUIET_RMS = 700.0
    private const val SEARCH = 3 * 16_000
    private const val KEEP_TAIL = 16_000

    fun quiet(rms: Double): Boolean = rms < QUIET_RMS

    fun shouldFlush(pendingSamples: Int, silentTailSamples: Int): Boolean {
        if (pendingSamples >= MAX_SAMPLES) return true
        return pendingSamples >= MIN_SAMPLES && silentTailSamples >= SILENCE_SAMPLES
    }

    /** Cuts continuous speech at the quietest recent spot and leaves the tail for the next portion. */
    fun cutAt(samples: ShortArray): Int {
        if (samples.size <= MAX_SAMPLES) return samples.size
        val from = (samples.size - SEARCH).coerceAtLeast(MIN_SAMPLES)
        val to = (samples.size - KEEP_TAIL).coerceAtLeast(from)
        val frame = 1_600
        var best = to
        var bestEnergy = Double.MAX_VALUE
        var at = from
        while (at <= to) {
            var energy = 0.0
            val start = (at - frame / 2).coerceAtLeast(0)
            val end = (at + frame / 2).coerceAtMost(samples.size)
            for (i in start until end) {
                val value = samples[i].toDouble()
                energy += value * value
            }
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = at
            }
            at += 320
        }
        return best.coerceIn(MIN_SAMPLES, samples.size)
    }
}
