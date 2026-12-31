package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineChoiceTest {
    @Test
    fun missingOrYandexChoiceBecomesGigaam() {
        assertEquals("gigaam", EngineChoice.resolveId(null))
        assertEquals("gigaam", EngineChoice.resolveId(""))
        assertEquals("gigaam", EngineChoice.resolveId("yandex"))
        assertEquals("gigachat", EngineChoice.resolveId("gigachat"))
        assertEquals("gigaam", EngineChoice.resolveId("gigaam"))
    }
}
