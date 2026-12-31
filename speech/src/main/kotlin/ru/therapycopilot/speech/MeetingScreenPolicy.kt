package ru.therapycopilot.speech

/** Rules for the meeting screen. A blank id is a new meeting, not the previous one. */
object MeetingScreenPolicy {
    fun shownMeetingId(recording: Boolean, selectedId: String, activeId: String): String =
        if (recording) activeId else selectedId

    fun isDraft(selectedId: String, recording: Boolean): Boolean = selectedId.isBlank() && !recording

    fun visibleLines(
        draft: Boolean,
        recording: Boolean,
        selectedId: String,
        activeId: String,
        lines: List<TranscriptLine>,
    ): List<TranscriptLine> {
        if (draft) return emptyList()
        if (!recording && selectedId != activeId) return emptyList()
        return lines
    }

    fun shouldOpen(selectedId: String, recording: Boolean, transcriptRunning: Boolean, activeId: String): Boolean =
        selectedId.isNotBlank() && !recording && !transcriptRunning && selectedId != activeId
}
