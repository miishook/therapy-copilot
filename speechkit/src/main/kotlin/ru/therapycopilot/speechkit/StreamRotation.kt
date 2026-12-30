package ru.therapycopilot.speechkit

/** One meeting contains many RecognizeStreaming sessions. Limits come from SpeechKit docs. */
object StreamRotation {
    const val MAX_SESSION_MS = 5 * 60 * 1000L
    const val MAX_SESSION_BYTES = 10 * 1024 * 1024
    const val PLANNED_MS = 4 * 60 * 1000L + 30_000L
    const val MAX_GAP_MS = 5_000L

    fun shouldRotate(sentMs: Long, sentBytes: Int, pauseMs: Long, force: Boolean = false): Boolean {
        if (force) return true
        if (sentMs >= MAX_SESSION_MS - 5_000L || sentBytes >= MAX_SESSION_BYTES - 64_000) return true
        return sentMs >= PLANNED_MS && pauseMs >= 400L
    }

    fun sessionsForMeeting(meetingMs: Long): Int {
        if (meetingMs <= 0L) return 0
        var sessions = 0
        var left = meetingMs
        while (left > 0L) {
            sessions += 1
            left -= PLANNED_MS
        }
        return sessions
    }
}
