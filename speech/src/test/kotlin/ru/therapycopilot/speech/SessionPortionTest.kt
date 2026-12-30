package ru.therapycopilot.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPortionTest {
    @Test
    fun pauseEndsAPortionAfterTwoSeconds() {
        assertFalse(SessionPortion.shouldFlush(16_000, 16_000))
        assertTrue(SessionPortion.shouldFlush(40_000, SessionPortion.SILENCE_SAMPLES))
        assertFalse(SessionPortion.shouldFlush(40_000, 1_000))
    }

    @Test
    fun continuousSpeechIsNotCutEveryThreeSeconds() {
        assertFalse(SessionPortion.shouldFlush(3 * 16_000, 0))
        assertTrue(SessionPortion.shouldFlush(SessionPortion.MAX_SAMPLES, 0))
    }

    @Test
    fun longSpeechIsCutAtTheQuietSpot() {
        val samples = ShortArray(SessionPortion.MAX_SAMPLES + 8_000) { 4_000 }
        val quiet = samples.size - 20_000
        for (i in quiet until quiet + 1_600) samples[i] = 20
        val cut = SessionPortion.cutAt(samples)
        assertTrue(cut in quiet - 800..quiet + 1_600)
        assertTrue(cut < samples.size)
    }
}
