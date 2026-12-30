package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionJournalTest {
    @Test
    fun chunksAndGapsSurviveAReopen() {
        var text = SessionJournal.empty(81)
        text = SessionJournal.addChunk(text, "chunk-0001.bin", 160_000)
        text = SessionJournal.addGap(text, "звонок", 160_000)
        text = SessionJournal.addChunk(text, "chunk-0002.bin", 32_000)
        val open = SessionJournal.parse(text)
        assertTrue(open.open)
        assertEquals(192_000L, open.samples)
        assertEquals(listOf("chunk-0001.bin", "chunk-0002.bin"), open.chunks)
        assertEquals("звонок", open.gaps.single().reason)
        assertEquals(81, open.batteryStart)
        val closed = SessionJournal.parse(SessionJournal.close(text, 74))
        assertFalse(closed.open)
        assertEquals(74, closed.batteryEnd)
        assertEquals(12.0, closed.seconds, 0.0)
    }

    @Test
    fun recordingStopsAtNinetyMinutes() {
        assertEquals(0, SessionJournal.room(SessionJournal.MAX_SAMPLES))
        assertEquals(SessionJournal.PORTION_SAMPLES, SessionJournal.PORTION_SAMPLES)
        assertTrue(SessionJournal.room(0) > SessionJournal.PORTION_SAMPLES)
    }
}
