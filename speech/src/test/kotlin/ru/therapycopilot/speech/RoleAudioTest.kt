package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleAudioTest {
    @Test
    fun shortReplyIsPaddedToOneAndAHalfSeconds() {
        val span = RoleAudio.span(atSamples = 16_000, endSamples = 20_000, availableEnd = 80_000)
        assertTrue(span.second - span.first >= RoleAudio.MIN_SAMPLES)
        assertTrue(span.first <= 16_000)
        assertTrue(span.second >= 20_000)
    }

    @Test
    fun missingFinalTimesUseTheCursorSpan() {
        val span = RoleAudio.cursorSpan(startMs = 0, endMs = 0, previousFinalMs = 1_200, cursorEndMs = 2_400)
        assertEquals(1_200L, span.first)
        assertEquals(2_400L, span.second)
    }
}
