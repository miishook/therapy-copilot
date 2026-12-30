package ru.therapycopilot.gigachat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.therapycopilot.speech.TranscriptLine

class RoleMarkupTest {
    private val lines = listOf(
        TranscriptLine("live", 0, "неясно", "как вы себя чувствуете", id = "s1-1", textVersion = 1),
        TranscriptLine("live", 16_000, "клиент", "тревожно", id = "s1-2", textVersion = 1, manual = true),
    )

    @Test
    fun validMarkupUpdatesOnlyUncorrectedLines() {
        val answer = RoleMarkup.parse("""{"utterances":[{"id":"s1-1","role":"THERAPIST","confidence":"high"},{"id":"s1-2","role":"CLIENT","confidence":"high"}]}""")!!
        val updated = RoleMarkup.apply(lines, answer, mapOf("s1-1" to 1, "s1-2" to 1))
        assertEquals("специалист", updated[0].role)
        assertEquals("клиент", updated[1].role)
        assertTrue(updated[1].manual)
    }

    @Test
    fun badJsonAndUnknownIdsLeaveTranscriptUntouched() {
        assertNull(RoleMarkup.parse("не json"))
        val answer = RoleAnswer(listOf(RoleGuess("missing", "THERAPIST")))
        val updated = RoleMarkup.apply(lines, answer, mapOf("s1-1" to 1, "s1-2" to 1))
        assertEquals(lines, updated)
    }

    @Test
    fun staleTextVersionIsIgnored() {
        val answer = RoleAnswer(listOf(RoleGuess("s1-1", "THERAPIST")))
        val updated = RoleMarkup.apply(lines, answer, mapOf("s1-1" to 2, "s1-2" to 1))
        assertEquals("неясно", updated[0].role)
    }
}
