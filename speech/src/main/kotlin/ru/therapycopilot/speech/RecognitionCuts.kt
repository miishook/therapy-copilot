package ru.therapycopilot.speech

import kotlin.math.abs
import kotlin.math.min

/** Cuts for GigaChat: pieces of 2 to 25 seconds with about 0.3 s of context on each side. */
object RecognitionCuts {
    const val RATE = 16_000
    const val PAD = 4_800
    const val MIN_PIECE = 32_000
    const val MAX_PIECE = 400_000
    private const val SEARCH = 48_000
    private const val FRAME = 320
    private const val SILENCE_PEAK = 0.001f

    fun silent(samples: FloatArray): Boolean = samples.none { abs(it) >= SILENCE_PEAK }

    /** Range inside [samples] with the context taken from [contextBefore] and [contextAfter]. */
    class Cut(val samples: FloatArray, val from: Int, val to: Int)

    /**
     * Splits continuous audio [audio] covering [from, to) into cuts whose padded length is at most
     * 25 seconds. Consecutive cuts share the boundary, so no sound is skipped.
     */
    fun cut(audio: FloatArray, from: Int, to: Int): List<Cut> {
        val out = ArrayList<Cut>()
        var start = from
        while (true) {
            val padStart = (start - PAD).coerceAtLeast(0)
            if (to - padStart + PAD <= MAX_PIECE || to - start <= MIN_PIECE) {
                out += Cut(audio.copyOfRange(padStart, min(audio.size, to + PAD)), start - padStart, to - padStart)
                return out
            }
            val latest = min(to - MIN_PIECE, padStart + MAX_PIECE - PAD)
            val split = quietest(audio, (latest - SEARCH).coerceAtLeast(start + MIN_PIECE), latest)
            out += Cut(audio.copyOfRange(padStart, min(audio.size, split + PAD)), start - padStart, split - padStart)
            start = split
        }
    }

    private fun quietest(audio: FloatArray, from: Int, to: Int): Int {
        var best = to
        var bestEnergy = Double.MAX_VALUE
        var at = from
        while (at + FRAME <= to + FRAME && at < audio.size) {
            var energy = 0.0
            for (i in at until min(at + FRAME, audio.size)) energy += audio[i].toDouble() * audio[i]
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = at
            }
            at += FRAME / 2
        }
        return best.coerceIn(from, to)
    }

    /** WAV-ready copy padded with silence to 2 seconds. */
    fun padded(cut: Cut): FloatArray {
        val wav = cut.samples.copyOf(maxOf(cut.samples.size, MIN_PIECE))
        if (silent(cut.samples.copyOfRange(cut.from, cut.to))) wav.fill(0f)
        return wav
    }
}

/** Joins VAD segments separated by a short pause while the joined speech stays under 2 seconds. */
class ShortJoiner(private val emit: (from: Long, to: Long, endedAt: Long) -> Unit) {
    private var from = -1L
    private var to = -1L
    private var endedAt = 0L

    fun add(start: Long, samples: Int, endedAt: Long) {
        val end = start + samples
        if (from >= 0 && (end - from > RecognitionCuts.MIN_PIECE + RecognitionCuts.PAD || start - to > MAX_GAP)) flush()
        if (from < 0) from = start
        to = end
        this.endedAt = endedAt
        if (to - from >= RecognitionCuts.MIN_PIECE) flush()
    }

    fun flush() {
        if (from < 0) return
        val f = from
        from = -1
        emit(f, to, endedAt)
    }

    private companion object {
        const val MAX_GAP = 24_000L
    }
}
