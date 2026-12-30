package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTrackerTest {
    @Test
    fun sameVoiceKeepsOneSpeakerAcrossPauses() {
        val tracker = SpeakerTracker()
        val voice = floatArrayOf(1f, 0f, 0f)
        assertEquals("SPEAKER_1", tracker.observe(voice, true).speakerId)
        assertEquals("SPEAKER_1", tracker.observe(floatArrayOf(0.99f, 0.02f, 0f), true).speakerId)
        assertEquals(1, tracker.speakerCount())
    }

    @Test
    fun differentVoiceBecomesSecondSpeakerAndCanReturn() {
        val tracker = SpeakerTracker()
        val first = floatArrayOf(1f, 0f, 0f)
        val second = floatArrayOf(0f, 1f, 0f)
        assertEquals("SPEAKER_1", tracker.observe(first, true).speakerId)
        assertEquals("SPEAKER_2", tracker.observe(second, true).speakerId)
        assertEquals("SPEAKER_1", tracker.observe(first, false).speakerId)
        assertEquals(2, tracker.speakerCount())
        assertTrue(tracker.changes >= 2)
    }

    @Test
    fun thirdDissimilarVoiceStaysUnknown() {
        val tracker = SpeakerTracker()
        tracker.observe(floatArrayOf(1f, 0f, 0f), true)
        tracker.observe(floatArrayOf(0f, 1f, 0f), true)
        assertEquals(SpeakerTracker.UNKNOWN, tracker.observe(floatArrayOf(0f, 0f, 1f), true).speakerId)
        assertEquals(2, tracker.speakerCount())
    }

    @Test
    fun textSplitsOnlyWhenWordTimesExist() {
        val words = listOf(
            SpeakerText.Word("привет", 0, 400),
            SpeakerText.Word("да", 800, 1000),
        )
        assertEquals("привет" to "да", SpeakerText.split(words, 600))
        assertNull(SpeakerText.split(emptyList(), 600))
    }
}
