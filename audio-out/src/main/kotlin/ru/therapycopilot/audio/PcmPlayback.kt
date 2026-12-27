package ru.therapycopilot.audio

object PcmPlayback {
    const val BLUETOOTH_RATE = 48_000
    const val TAIL_MS = 140
    const val FADE_MS = 8

    fun prepare(samples: FloatArray, sampleRate: Int): PreparedPcm {
        val rate = if (sampleRate > 0) BLUETOOTH_RATE else sampleRate
        val resampled = resample(samples, sampleRate, rate)
        val faded = fadeEdges(resampled, rate, FADE_MS)
        val withTail = appendSilence(faded, rate, TAIL_MS)
        return PreparedPcm(withTail, rate)
    }

    fun resample(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (samples.isEmpty() || fromRate <= 0 || toRate <= 0 || fromRate == toRate) return samples
        val outLen = ((samples.size.toLong() * toRate) / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val step = fromRate.toDouble() / toRate
        val last = samples.lastIndex
        for (index in 0 until outLen) {
            val position = index * step
            val left = position.toInt().coerceIn(0, last)
            val right = (left + 1).coerceAtMost(last)
            val fraction = (position - left).toFloat()
            out[index] = samples[left] * (1f - fraction) + samples[right] * fraction
        }
        return out
    }

    fun fadeEdges(samples: FloatArray, sampleRate: Int, edgeMs: Int): FloatArray {
        if (samples.size < 4 || sampleRate <= 0 || edgeMs <= 0) return samples
        val edge = (sampleRate * edgeMs / 1000).coerceAtMost(samples.size / 2)
        if (edge <= 1) return samples
        val out = samples.copyOf()
        for (index in 0 until edge) {
            val gain = index.toFloat() / edge
            out[index] *= gain
            out[out.lastIndex - index] *= gain
        }
        return out
    }

    fun appendSilence(samples: FloatArray, sampleRate: Int, tailMs: Int): FloatArray {
        val extra = if (sampleRate > 0 && tailMs > 0) sampleRate * tailMs / 1000 else 0
        if (extra <= 0) return samples
        return samples + FloatArray(extra)
    }
}

data class PreparedPcm(
    val samples: FloatArray,
    val sampleRate: Int,
)
