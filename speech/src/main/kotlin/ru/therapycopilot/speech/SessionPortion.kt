package ru.therapycopilot.speech

/** When a live session portion is long enough to save and transcribe. */
object SessionPortion {
    const val MIN_SAMPLES = 16_000
    const val MAX_SAMPLES = 3 * 16_000
    const val SILENCE_SAMPLES = 16_000 * 35 / 100
    const val QUIET_PEAK = 500

    fun shouldFlush(pendingSamples: Int, silentTailSamples: Int): Boolean {
        if (pendingSamples >= MAX_SAMPLES) return true
        return pendingSamples >= MIN_SAMPLES && silentTailSamples >= SILENCE_SAMPLES
    }
}
