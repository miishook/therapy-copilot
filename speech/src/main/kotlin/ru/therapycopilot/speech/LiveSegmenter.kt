package ru.therapycopilot.speech

import kotlin.math.sqrt

data class LiveCut(
    val startSample: Long,
    val samples: FloatArray,
    val final: Boolean,
)

/**
 * Splits a live 16 kHz stream into unfinished speech and finished phrases.
 * Partials look at the current unfinished audio. Finals happen on a pause,
 * or near 20 seconds at the quietest boundary. Audio stays in a fixed buffer.
 */
class LiveSegmenter(
    private val partialEvery: Int = 16_000 * 5 / 2,
    private val pauseSamples: Int = 16_000 * 55 / 100,
    private val maxSamples: Int = 20 * 16_000,
    private val minSpeech: Int = 16_000 * 35 / 100,
) {
    private val buffer = FloatArray(maxSamples + 16_000)
    private var filled = 0
    private var origin = 0L
    private var speech = 0
    private var silence = 0
    private var sincePartial = 0
    private var heard = false
    private var noise = 0.002
    var blocks: Int = 0
        private set
    var speechBlocks: Int = 0
        private set
    var lastRms: Double = 0.0
        private set
    var maxRms: Double = 0.0
        private set
    var speechSamples: Int = 0
        private set

    fun startAt(sample: Long) {
        origin = sample
        filled = 0
        speech = 0
        silence = 0
        sincePartial = 0
        heard = false
        noise = 0.002
        blocks = 0
        speechBlocks = 0
        lastRms = 0.0
        maxRms = 0.0
        speechSamples = 0
    }

    fun originSample(): Long = origin

    fun bufferedSamples(): Int = filled

    fun accept(samples: FloatArray): List<LiveCut> {
        val cuts = ArrayList<LiveCut>()
        var offset = 0
        while (offset < samples.size) {
            val room = buffer.size - filled
            if (room <= 0) {
                cuts += cutLong()
                continue
            }
            val take = minOf(room, samples.size - offset)
            samples.copyInto(buffer, filled, offset, offset + take)
            note(buffer, filled, take)
            filled += take
            offset += take
            sincePartial += take
            if (filled >= maxSamples) cuts += cutLong()
            else if (heard && speech >= 1_600 && silence >= pauseSamples) cuts += finishPhrase()
            else if (heard && sincePartial >= partialEvery && speech >= minSpeech) {
                sincePartial = 0
                cuts += LiveCut(origin, buffer.copyOf(filled), final = false)
            }
        }
        return cuts
    }

    fun finish(): LiveCut? {
        if (filled == 0 || !heard) {
            origin += filled
            filled = 0
            return null
        }
        return finishPhrase()
    }

    private fun note(data: FloatArray, from: Int, count: Int) {
        var energy = 0.0
        for (i in from until from + count) energy += data[i] * data[i]
        val rms = sqrt(energy / count.coerceAtLeast(1))
        blocks += 1
        lastRms = rms
        if (rms > maxRms) maxRms = rms
        val threshold = (noise * 2.8).coerceIn(MIN_SPEECH_RMS, SPEECH_RMS)
        if (rms >= threshold) {
            heard = true
            speech += count
            speechSamples += count
            speechBlocks += 1
            silence = 0
        } else {
            noise = noise * 0.95 + rms * 0.05
            if (heard) silence += count
        }
    }

    private fun finishPhrase(): LiveCut {
        val cut = LiveCut(origin, buffer.copyOf(filled), final = true)
        origin += filled
        filled = 0
        speech = 0
        silence = 0
        sincePartial = 0
        heard = false
        return cut
    }

    private fun cutLong(): LiveCut {
        val window = 1_600
        var best = (filled - 2 * 16_000).coerceAtLeast(8 * 16_000)
        var bestScore = Double.MAX_VALUE
        var at = 8 * 16_000
        val limit = (filled - 16_000).coerceAtMost(filled)
        while (at + window <= limit) {
            var energy = 0.0
            for (i in at until at + window) energy += buffer[i] * buffer[i]
            if (energy < bestScore) {
                bestScore = energy
                best = at + window / 2
            }
            at += 320
        }
        val cutAt = best.coerceIn(8 * 16_000, filled)
        val cut = LiveCut(origin, buffer.copyOf(cutAt), final = true)
        val remain = filled - cutAt
        if (remain > 0) buffer.copyInto(buffer, 0, cutAt, filled)
        filled = remain
        origin += cutAt
        speech = if (heard) filled else 0
        silence = 0
        sincePartial = 0
        heard = filled > 0
        return cut
    }

    companion object {
        const val SPEECH_RMS = 0.018
        const val MIN_SPEECH_RMS = 0.006
    }
}
