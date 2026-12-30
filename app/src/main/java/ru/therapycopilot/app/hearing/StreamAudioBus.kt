package ru.therapycopilot.app.hearing

import ru.therapycopilot.speech.PcmWindow

/** Microphone bytes for streaming recognition. Capture never waits for the network. */
object StreamAudioBus {
    val window = PcmWindow()
    @Volatile var active: Boolean = false
    @Volatile var capturedSamples: Long = 0
    @Volatile var sentSamples: Long = 0
    @Volatile var lastCaptureNanos: Long = 0
    @Volatile var lastSendNanos: Long = 0
    @Volatile var lastQueueWaitMs: Int = 0

    @Synchronized
    fun reset() {
        window.clear()
        capturedSamples = 0
        sentSamples = 0
        lastCaptureNanos = 0
        lastSendNanos = 0
        lastQueueWaitMs = 0
    }

    fun offer(pcm: ByteArray) {
        if (!active || pcm.isEmpty()) return
        window.append(pcm)
        capturedSamples = window.endSample()
        lastCaptureNanos = System.nanoTime()
    }
}
