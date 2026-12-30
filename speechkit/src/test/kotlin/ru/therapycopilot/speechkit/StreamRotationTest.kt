package ru.therapycopilot.speechkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRotationTest {
    @Test
    fun plannedRotationWaitsForAShortPauseButNotPastTheLimit() {
        assertFalse(StreamRotation.shouldRotate(sentMs = 60_000, sentBytes = 1_000, pauseMs = 800))
        assertTrue(StreamRotation.shouldRotate(sentMs = StreamRotation.PLANNED_MS, sentBytes = 1_000, pauseMs = 500))
        assertFalse(StreamRotation.shouldRotate(sentMs = StreamRotation.PLANNED_MS, sentBytes = 1_000, pauseMs = 0))
        assertTrue(StreamRotation.shouldRotate(sentMs = StreamRotation.MAX_SESSION_MS - 1_000, sentBytes = 1_000, pauseMs = 0))
    }

    @Test
    fun ninetyMinuteMeetingUsesManySequentialSessions() {
        assertEquals(20, StreamRotation.sessionsForMeeting(90L * 60L * 1000L))
        assertTrue(StreamRotation.sessionsForMeeting(90L * 60L * 1000L) > 1)
    }
}
