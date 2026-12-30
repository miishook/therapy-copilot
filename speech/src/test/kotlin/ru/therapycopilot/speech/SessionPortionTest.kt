package ru.therapycopilot.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPortionTest {
    @Test
    fun pauseEndsAPortionAfterOneSecond() {
        assertFalse(SessionPortion.shouldFlush(8_000, 8_000))
        assertTrue(SessionPortion.shouldFlush(20_000, SessionPortion.SILENCE_SAMPLES))
        assertFalse(SessionPortion.shouldFlush(20_000, 1_000))
    }

    @Test
    fun longSpeechIsCutWithoutWaitingTenSeconds() {
        assertTrue(SessionPortion.shouldFlush(SessionPortion.MAX_SAMPLES, 0))
        assertTrue(SessionPortion.MAX_SAMPLES < 10 * 16_000)
    }
}
