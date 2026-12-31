package ru.therapycopilot.app.hearing

import ru.therapycopilot.speech.PcmBlockQueue

/** Live microphone blocks for local GigaAM. Capture never waits for recognition. */
object GigaamLiveBus {
    val queue = PcmBlockQueue()
    @Volatile var active: Boolean = false
    @Volatile var ended: Boolean = true
    @Volatile var generation: Int = 0
    @Volatile var capturedSamples: Long = 0
    @Volatile var originSamples: Long = 0
    @Volatile var level: Float = 0f
    @Volatile var blocks: Long = 0
    @Volatile var lastRms: Double = 0.0
    @Volatile var maxRms: Double = 0.0

    @Synchronized
    fun reset(origin: Long) {
        generation += 1
        queue.clear()
        originSamples = origin
        capturedSamples = origin
        level = 0f
        blocks = 0
        lastRms = 0.0
        maxRms = 0.0
        active = false
        ended = false
    }

    fun offer(pcm: ByteArray, rms: Double) {
        level = (rms / 8_000.0).toFloat().coerceIn(0f, 1f)
        lastRms = rms
        if (rms > maxRms) maxRms = rms
        blocks += 1
        if (!active || pcm.size < 2) return
        val samples = ShortArray(pcm.size / 2) { index ->
            val lo = pcm[index * 2].toInt() and 0xff
            val hi = pcm[index * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            value.toShort()
        }
        queue.offer(samples)
        capturedSamples += samples.size
        samples.fill(0)
    }
}
