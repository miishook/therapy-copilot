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

    @Test
    fun reusedFinalIndexKeepsEarlierUtterance() {
        val live = LiveTranscript()
        live.showFinal("s1", 0, 0, 16_000, "неясно", "первая")
        live.showFinal("s1", 0, 32_000, 48_000, "неясно", "вторая")
        assertEquals(listOf("первая", "вторая"), live.finals().map { it.text })
    }

    @Test
    fun rawFinalDoesNotEraseNormalizedRefinement() {
        val live = LiveTranscript()
        live.showFinal("s1", 1, 0, 16_000, "неясно", "привет как дела")
        assertTrue(live.refine("s1", 1, "Привет, как дела?"))
        live.showFinal("s1", 1, 0, 16_000, "неясно", "привет как дела")
        assertEquals("Привет, как дела?", live.finals().single().text)
        live.restore(live.finals(), 16_000)
        assertTrue(live.refine("s1", 1, "Привет, как дела?"))
        assertEquals("Привет, как дела?", live.finals().single().text)
    }

    @Test
    fun unknownSpeakersAreNotJoined() {
        val lines = listOf(
            TranscriptLine("live", 0, "неясно", "один", id = "a", endSamples = 8_000, speakerId = "UNKNOWN"),
            TranscriptLine("live", 8_000, "неясно", "два", id = "b", endSamples = 16_000, speakerId = "UNKNOWN"),
            TranscriptLine("live", 16_000, "неясно", "три", id = "c", endSamples = 24_000, speakerId = "SPEAKER_1"),
            TranscriptLine("live", 24_000, "неясно", "четыре", id = "d", endSamples = 32_000, speakerId = "SPEAKER_1"),
        )
        val blocks = TranscriptView.blocks(lines)
        assertEquals(3, blocks.size)
        assertEquals("три четыре", blocks.last().text)
        assertEquals(listOf("c", "d"), blocks.last().lineIds)
    }

    @Test
    fun thousandFinalsSurviveJournalRoundTrip() {
        val live = LiveTranscript()
        repeat(1000) { index ->
            val at = index * 16_000L
            live.showPartial(at, "черновик $index")
            live.showFinal("s1", index.toLong(), at, at + 8_000, "неясно", "реплика $index")
            if (index % 2 == 0) live.refine("s1", index.toLong(), "Реплика $index.")
        }
        val stored = TranscriptJournal.writeAll(live.finals())
        val loaded = TranscriptJournal.parse(stored).lines
        assertEquals(1000, loaded.size)
        assertEquals("Реплика 0.", loaded.first().text)
        assertEquals("реплика 0", loaded.first().rawText)
        assertEquals(1000, TranscriptJournal.mergeKeeping(loaded, loaded.takeLast(3)).size)
        val ninetyMinutes = 90L * 60L * 16_000L
        assertEquals(90 * 60, (ninetyMinutes / 16_000L).toInt())
    }
}
