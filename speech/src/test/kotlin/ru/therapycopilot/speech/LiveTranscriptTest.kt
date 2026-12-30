package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranscriptTest {
    @Test
    fun partialLineIsReplacedAndFinalKeepsOneCopy() {
        val live = LiveTranscript()
        live.showPartial(0, "Мне кажется что я")
        live.showPartial(0, "Мне кажется что я постоянно тревожусь")
        assertEquals(1, live.visible().size)
        assertTrue(live.visible().single().partial)
        assertEquals("Мне кажется что я постоянно тревожусь", live.visible().single().text)

        assertTrue(live.showFinal(0, 32_000, "собеседник", "Мне кажется, что я постоянно тревожусь."))
        assertEquals(1, live.visible().size)
        assertFalse(live.visible().single().partial)
        assertEquals("Мне кажется, что я постоянно тревожусь.", live.visible().single().text)
        assertEquals("собеседник", live.visible().single().role)

        assertFalse(live.showFinal(0, 32_000, "собеседник", "Мне кажется, что я постоянно тревожусь."))
        assertEquals(1, live.finals().size)
    }

    @Test
    fun unknownRoleIsNotGuessed() {
        val live = LiveTranscript()
        live.showFinal(0, 16_000, "неясно", "да")
        assertEquals("неясно", live.finals().single().role)
    }

    @Test
    fun gapStaysVisible() {
        val live = LiveTranscript()
        live.showGap(16_000, "связь оборвалась")
        assertEquals("связь оборвалась", live.visible().single().note)
    }
}
