package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingScreenPolicyTest {
    @Test
    fun blankSelectionStaysANewMeeting() {
        assertEquals("", MeetingScreenPolicy.shownMeetingId(recording = false, selectedId = "", activeId = "meeting-a"))
        assertTrue(MeetingScreenPolicy.isDraft("", recording = false))
        val old = listOf(TranscriptLine("live", 0, "неясно", "фраза встречи А", id = "a1"))
        assertTrue(MeetingScreenPolicy.visibleLines(true, false, "", "meeting-a", old).isEmpty())
        assertFalse(MeetingScreenPolicy.shouldOpen("", recording = false, transcriptRunning = false, activeId = "meeting-a"))
    }

    @Test
    fun recordingKeepsTheActiveMeeting() {
        assertEquals("meeting-b", MeetingScreenPolicy.shownMeetingId(recording = true, selectedId = "", activeId = "meeting-b"))
        assertFalse(MeetingScreenPolicy.isDraft("", recording = true))
    }
}
