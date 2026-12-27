package ru.therapycopilot.speech

data class SpeakerWindowScore(
    val startSample: Int,
    val similarityToAnchor: Float,
)

object SpeakerTurnSplit {
    const val SAMPLE_RATE = 16_000
    const val WINDOW_SAMPLES = 24_000
    const val TAIL_SAMPLES = 16_000
    const val HOP_SAMPLES = 8_000
    const val MIN_PIECE_SAMPLES = 24_000
    const val CHANGE_BELOW = 0.55f
    const val CONFIRM_WINDOWS = 2

    fun windowStarts(sampleCount: Int, windowSamples: Int = WINDOW_SAMPLES, hopSamples: Int = HOP_SAMPLES): List<Int> {
        if (sampleCount < windowSamples || windowSamples <= 0 || hopSamples <= 0) return emptyList()
        val starts = ArrayList<Int>()
        var start = 0
        while (start + windowSamples <= sampleCount) {
            starts += start
            start += hopSamples
        }
        val last = sampleCount - windowSamples
        if (starts.last() != last) starts += last
        return starts
    }

    fun cutAfterAnchor(
        sampleCount: Int,
        windows: List<SpeakerWindowScore>,
        changeBelow: Float = CHANGE_BELOW,
        minPieceSamples: Int = MIN_PIECE_SAMPLES,
        confirmWindows: Int = CONFIRM_WINDOWS,
    ): Int? {
        if (windows.size < confirmWindows + 1 || confirmWindows <= 0) return null
        for (index in 1..windows.size - confirmWindows) {
            val changed = (0 until confirmWindows).all { offset ->
                windows[index + offset].similarityToAnchor < changeBelow
            }
            if (!changed) continue
            val cut = windows[index].startSample
            if (cut >= minPieceSamples && sampleCount - cut >= minPieceSamples) return cut
        }
        return null
    }
}
