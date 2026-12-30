package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranscriptTest {
    @Test
    fun partialBecomesOneFinalAndRefinementUpdatesThatFinal() {
        val live = LiveTranscript()
        live.showPartial(0, "Я думаю")
        live.showPartial(0, "Я думаю, что в последнее время стал тревожнее")
        assertEquals(1, live.visible().size)
        assertTrue(live.visible().single().partial)

        assertTrue(live.showFinal("s1", 1, 0, 32_000, "неясно", "я думаю что в последнее время стал тревожнее"))
        assertEquals(1, live.finals().size)
        assertTrue(live.refine("s1", 1, "Я думаю, что в последнее время стал тревожнее."))
        assertEquals("Я думаю, что в последнее время стал тревожнее.", live.finals().single().text)
        assertFalse(live.visible().single().partial)
    }

    @Test
    fun repeatedWordsStayAndLateRefinementDoesNotRewriteAnotherLine() {
        val live = LiveTranscript()
        live.showFinal("s1", 1, 0, 16_000, "клиент", "да")
        live.showFinal("s1", 2, 16_000, 32_000, "клиент", "да")
        live.showFinal("s2", 1, 32_000, 48_000, "терапевт", "хорошо")
        assertTrue(live.refine("s1", 1, "Да."))
        assertEquals(listOf("Да.", "да", "хорошо"), live.finals().map { it.text })
    }

    @Test
    fun emptyPartialDoesNotRemoveConfirmedText() {
        val live = LiveTranscript()
        live.showFinal("s1", 1, 0, 16_000, "неясно", "первая фраза")
        live.showPartial(16_000, "")
        assertEquals("первая фраза", live.finals().single().text)
    }
}
