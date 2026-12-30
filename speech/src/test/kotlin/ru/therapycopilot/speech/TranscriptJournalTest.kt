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
        assertEquals("клиент", TranscriptJournal.shownRole("собеседник"))
        assertEquals("собеседник", TranscriptJournal.roleTitle(HeardRole.INTERLOCUTOR))
        assertEquals("неясно", TranscriptJournal.roleTitle(HeardRole.UNCLEAR))
        assertEquals(HeardRole.SPECIALIST, RoleClassifier.twoRoles(0.80f))
        assertEquals(HeardRole.INTERLOCUTOR, RoleClassifier.twoRoles(0.20f))
        assertEquals(HeardRole.SPECIALIST, RoleClassifier.twoRoles(0.50f))
    }

    @Test
    fun finishedQueueHasNoNextPortion() {
        val text = TranscriptJournal.add(TranscriptJournal.empty(), "chunk-0001.bin", 0, 16_000, "неясно", "да")
        assertNull(TranscriptJournal.nextChunk(listOf("chunk-0001.bin"), TranscriptJournal.parse(text).done))
        assertEquals("неясно", TranscriptJournal.parse(text).lines.single().role)
        assertEquals("клиент", TranscriptJournal.shownRole("клиент"))
        assertEquals("специалист", TranscriptJournal.shownRole("специалист"))
        assertEquals("неясно", TranscriptJournal.shownRole("неясно"))
        assertEquals(0, TranscriptJournal.lagSeconds(16_000, 16_000))
    }
}
