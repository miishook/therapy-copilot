package ru.therapycopilot.app.hearing

import ru.therapycopilot.speech.PcmBlockQueue

/** Live microphone blocks for local GigaAM. Capture never waits for recognition. */
object GigaamLiveBus {
    val queue = PcmBlockQueue()
    @Volatile var active: Boolean = false
    @Volatile var capturedSamples: Long = 0
    @Volatile var originSamples: Long = 0
    @Volatile var level: Float = 0f

    @Synchronized
    fun reset(origin: Long) {
        queue.clear()
        originSamples = origin
        capturedSamples = origin
        level = 0f
        active = false
    }

    fun offer(pcm: ByteArray, rms: Double) {
        level = (rms / 8_000.0).toFloat().coerceIn(0f, 1f)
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
