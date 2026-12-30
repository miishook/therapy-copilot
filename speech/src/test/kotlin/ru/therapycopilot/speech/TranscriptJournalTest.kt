package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranscriptJournalTest {
    @Test
    fun queueContinuesAfterTheLastFinishedPortion() {
        var text = TranscriptJournal.empty()
        text = TranscriptJournal.add(text, "chunk-0001.bin", 0, 160_000, "специалист", "добрый день")
        val snap = TranscriptJournal.parse(text)
        assertEquals("chunk-0002.bin", TranscriptJournal.nextChunk(listOf("chunk-0001.bin", "chunk-0002.bin"), snap.done))
        assertEquals(10, TranscriptJournal.lagSeconds(320_000, snap.samples))
        assertEquals("специалист", snap.lines.single().role)
        assertEquals("клиент", TranscriptJournal.roleTitle(HeardRole.INTERLOCUTOR))
        assertEquals("неясно", TranscriptJournal.roleTitle(HeardRole.UNCLEAR))
    }

    @Test
    fun finishedQueueHasNoNextPortion() {
        val text = TranscriptJournal.add(TranscriptJournal.empty(), "chunk-0001.bin", 0, 16_000, "неясно", "да")
        assertNull(TranscriptJournal.nextChunk(listOf("chunk-0001.bin"), TranscriptJournal.parse(text).done))
        assertEquals(0, TranscriptJournal.lagSeconds(16_000, 16_000))
    }
}
