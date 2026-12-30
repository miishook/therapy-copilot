package ru.therapycopilot.audio

enum class PauseDecision {
    SPEAK,
    SCREEN_ONLY,
    CANCELLED,
}

object PauseGate {
    const val TIMEOUT_MS = 4_000L

    fun decide(
        elapsedMs: Long,
        speechActive: Boolean,
        cancelled: Boolean,
        timeoutMs: Long = TIMEOUT_MS,
    ): PauseDecision? {
        if (cancelled) return PauseDecision.CANCELLED
        if (!speechActive) return PauseDecision.SPEAK
        if (elapsedMs >= timeoutMs) return PauseDecision.SCREEN_ONLY
        return null
    }

    fun speechResumedDuringPlayback(speechActive: Boolean): Boolean = speechActive
}
