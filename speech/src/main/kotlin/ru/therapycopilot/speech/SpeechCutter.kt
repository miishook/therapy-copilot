package ru.therapycopilot.speech

import kotlin.math.abs

/** Recent captured audio in memory, addressed by absolute sample index. */
class AudioRing(private val capacity: Int = 60 * 16_000) {
    private val data = FloatArray(capacity)
    var end = 0L
        private set

    fun append(chunk: FloatArray) {
        for (sample in chunk) data[(end++ % capacity).toInt()] = sample
    }

    fun copy(from: Long, to: Long): FloatArray {
        val a = from.coerceIn(maxOf(0, end - capacity), end)
        val b = to.coerceIn(a, end)
        return FloatArray((b - a).toInt()) { data[((a + it) % capacity).toInt()] }
    }

    fun clear() = data.fill(0f)
}

/** [samples] includes padding; [speechSamples] is the speech length without it. */
class SpeechPiece(val samples: FloatArray, val speechSamples: Int, val endedAt: Long, val voice: FloatArray?)

/**
 * Builds pieces for GigaChat from pause-detected segments. Call from one thread only.
 * Neighbouring segments of one voice are merged; pieces never overlap.
 */
class SpeechCutter(
    private val ring: AudioRing,
    private val voiceOf: (FloatArray) -> FloatArray?,
    private val emit: (SpeechPiece) -> Unit,
) {
    private var start = -1L
    private var stop = -1L
    private var speech = 0
    private var endedAt = 0L
    private var voice: FloatArray? = null
    private var emittedUntil = 0L

    val holding: Boolean get() = start >= 0

    fun add(from: Long, to: Long, endedAtMs: Long) {
        if (to <= from) return
        val core = ring.copy(from, to)
        if (core.none { abs(it) >= 0.001f }) return
        val next = voiceOf(core)
        core.fill(0f)
        if (holding) {
            val previous = voice
            val sameVoice = previous == null || next == null || RoleClassifier.cosine(previous, next) >= SpeakerTurnSplit.CHANGE_BELOW
            val fits = from - stop <= MERGE_GAP && to - start + 2 * PAD <= MAX
            if (sameVoice && fits) {
                stop = to
                speech += (to - from).toInt()
                endedAt = endedAtMs
                if (previous == null) voice = next
                return
            }
            flush(limit = from)
        }
        start = from
        stop = to
        speech = (to - from).toInt()
        endedAt = endedAtMs
        voice = next
    }

    /** Releases the held piece once the pause is long enough. */
    fun tick(speaking: Boolean) {
        if (!holding) return
        val quiet = ring.end - stop
        val hold = if (speech < MIN) HOLD_SHORT else HOLD
        if ((!speaking && quiet >= hold) || quiet >= HOLD_MAX) flush()
    }

    fun flush(limit: Long = Long.MAX_VALUE) {
        if (!holding) return
        val from = maxOf(start - PAD, emittedUntil, 0)
        val to = minOf(stop + PAD, limit, ring.end)
        val audio = ring.copy(from, to)
        val bounds = splitPoints(audio)
        for (i in 0 until bounds.size - 1) {
            val a = bounds[i]
            val b = bounds[i + 1]
            val part = if (bounds.size == 2) audio else audio.copyOfRange(a, b)
            val partSpeech = if (bounds.size == 2) speech else b - a
            val tailMs = (audio.size - b) * 1000L / 16_000
            emit(SpeechPiece(part, partSpeech, endedAt - tailMs, voice))
        }
        if (bounds.size > 2) audio.fill(0f)
        emittedUntil = to
        start = -1
        voice = null
    }

    companion object {
        const val MIN = 32_000
        const val MAX = 400_000
        const val PAD = 4_800
        const val HOLD = 9_600
        const val HOLD_SHORT = 19_200
        const val MERGE_GAP = 19_200
        const val HOLD_MAX = 64_000

        /** Boundaries of gapless parts of at most 25 seconds, cut at the quietest spot. */
        fun splitPoints(audio: FloatArray): List<Int> {
            val points = arrayListOf(0)
            var at = 0
            while (audio.size - at > MAX) {
                val latest = minOf(at + MAX, audio.size - MIN)
                at = quietest(audio, maxOf(at + MIN, latest - 5 * 16_000), latest)
                points += at
            }
            points += audio.size
            return points
        }

        private fun quietest(audio: FloatArray, from: Int, to: Int): Int {
            val frame = 1_600
            var best = to
            var bestEnergy = Double.MAX_VALUE
            var at = from
            while (at <= to) {
                var energy = 0.0
                for (i in maxOf(0, at - frame / 2) until minOf(audio.size, at + frame / 2)) energy += audio[i].toDouble() * audio[i]
                if (energy < bestEnergy) {
                    bestEnergy = energy
                    best = at
                }
                at += 320
            }
            return best
        }
    }
}
