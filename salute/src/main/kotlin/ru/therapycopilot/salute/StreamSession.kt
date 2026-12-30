package ru.therapycopilot.salute

import ru.therapycopilot.speech.LiveTranscript

data class StreamDecision(
    val reconnect: Boolean = false,
    val refreshToken: Boolean = false,
    val finished: Boolean = false,
)

/**
 * Applies stream events to the transcript.
 * Recognition does not wait for hint generation.
 */
class StreamSession(
    private val live: LiveTranscript = LiveTranscript(),
) {
    var reconnects: Int = 0
        private set
    var errors: Int = 0
        private set
    var processedEndSample: Long = 0
        private set
    private var streamOriginSample: Long = 0
    private var closed = false

    fun transcript(): LiveTranscript = live

    fun beginStream(originSample: Long) {
        streamOriginSample = originSample
        closed = false
    }

    fun onPartial(text: String, startMs: Long) {
        val at = streamOriginSample + startMs * 16
        live.showPartial(at, text)
    }

    fun onFinal(text: String, startMs: Long, processedEndMs: Long, role: String, note: String = ""): Boolean {
        val at = streamOriginSample + startMs * 16
        val end = streamOriginSample + processedEndMs * 16
        val added = live.showFinal(at, end, role, text, note)
        if (end > processedEndSample) processedEndSample = end
        return added
    }

    fun onDisconnect(stopping: Boolean): StreamDecision {
        closed = true
        if (stopping) return StreamDecision(finished = true)
        errors += 1
        reconnects += 1
        live.showGap(processedEndSample, "связь с SaluteSpeech оборвалась, расшифровка продолжится")
        return StreamDecision(reconnect = true, refreshToken = true)
    }

    fun tokenNeedsRefresh(expiresAtMillis: Long, nowMillis: Long): Boolean =
        expiresAtMillis - nowMillis < 60_000

    fun hintsBlockRecognition(): Boolean = false
}
