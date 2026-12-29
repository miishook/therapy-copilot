package ru.therapycopilot.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class SoundLevel(val peakDb: Double?, val averageDb: Double?, val clipped: Int)

/** In-memory 16 kHz mono PCM for the sound check. Never written to disk. */
class SoundCheckBuffer(val capacity: Int = SAMPLE_RATE * SECONDS) {
    val samples = ShortArray(capacity)

    var size = 0
        private set

    val full: Boolean get() = size >= capacity

    /** Appends interleaved PCM, mixing channels to mono the same way live capture does. */
    fun append(input: ShortArray, count: Int, channels: Int) {
        val width = channels.coerceAtLeast(1)
        val frames = minOf(count.coerceIn(0, input.size) / width, capacity - size)
        for (i in 0 until frames) {
            samples[size++] = if (width == 1) {
                input[i]
            } else {
                var sum = 0
                for (channel in 0 until width) sum += input[i * width + channel]
                (sum / width).toShort()
            }
        }
    }

    fun level(): SoundLevel {
        var peak = 0
        var energy = 0.0
        var clipped = 0
        for (i in 0 until size) {
            val value = samples[i].toInt()
            val magnitude = abs(value)
            if (magnitude > peak) peak = magnitude
            if (magnitude >= 32_700) clipped++
            energy += value.toDouble() * value
        }
        if (peak == 0) return SoundLevel(null, null, 0)
        return SoundLevel(db(peak.toDouble()), db(sqrt(energy / size)), clipped)
    }

    fun clear() {
        samples.fill(0)
        size = 0
    }

    private fun db(value: Double): Double = 20 * log10(value / 32768.0)

    companion object {
        const val SAMPLE_RATE = 16_000
        const val SECONDS = 20
    }
}
