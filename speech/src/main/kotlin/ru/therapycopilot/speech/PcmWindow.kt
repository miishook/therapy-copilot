package ru.therapycopilot.speech

/**
 * Recent microphone bytes for the stream sender.
 * Old bytes leave the window only after they are already stored and sent.
 */
class PcmWindow(private val maxSamples: Int = 120 * 16_000) {
    private var startSample = 0L
    private var pcm = ByteArray(0)

    @Synchronized
    fun append(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        pcm += bytes
    }

    @Synchronized
    fun endSample(): Long = startSample + pcm.size / 2

    @Synchronized
    fun startSample(): Long = startSample

    @Synchronized
    fun queuedSamples(): Int = pcm.size / 2

    @Synchronized
    fun read(fromSample: Long, maxSamples: Int): ByteArray? {
        if (fromSample < startSample || fromSample >= endSample() || maxSamples <= 0) return null
        val offset = ((fromSample - startSample) * 2).toInt()
        val available = pcm.size - offset
        val take = minOf(available, maxSamples * 2)
        if (take < 2) return null
        return pcm.copyOfRange(offset, offset + take - take % 2)
    }

    /** Drops samples that are both saved and already sent. Unsent audio stays. */
    @Synchronized
    fun forgetBefore(sample: Long) {
        val keepFrom = sample.coerceAtLeast(startSample).coerceAtMost(endSample())
        val drop = ((keepFrom - startSample) * 2).toInt()
        if (drop <= 0) return
        pcm = pcm.copyOfRange(drop, pcm.size)
        startSample = keepFrom
    }

    @Synchronized
    fun overLimit(): Boolean = pcm.size / 2 > maxSamples

    @Synchronized
    fun clear() {
        pcm.fill(0)
        pcm = ByteArray(0)
        startSample = 0L
    }
}
