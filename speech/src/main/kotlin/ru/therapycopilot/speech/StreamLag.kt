package ru.therapycopilot.speech

/** Lag uses processed audio, so a pause in speech is not counted as delay. */
object StreamLag {
    fun recognitionLagSeconds(capturedSamples: Long, processedSamples: Long): Int =
        (((capturedSamples - processedSamples).coerceAtLeast(0)) / 16_000L).toInt()

    fun unsentSeconds(capturedSamples: Long, sentSamples: Long): Int =
        (((capturedSamples - sentSamples).coerceAtLeast(0)) / 16_000L).toInt()

    fun millis(startNanos: Long, endNanos: Long): Int =
        (((endNanos - startNanos).coerceAtLeast(0)) / 1_000_000L).toInt()
}
