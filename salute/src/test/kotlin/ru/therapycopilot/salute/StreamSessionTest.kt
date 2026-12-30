package ru.therapycopilot.salute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSessionTest {
    @Test
    fun reconnectKeepsOneFinalLineAndAsksForANewToken() {
        val session = StreamSession()
        session.beginStream(0)
        session.onPartial("привет", 0)
        assertTrue(session.onFinal("привет", 0, 1_000, "специалист"))
        val decision = session.onDisconnect(stopping = false)
        assertTrue(decision.reconnect)
        assertTrue(decision.refreshToken)
        session.beginStream(session.processedEndSample)
        assertFalse(session.onFinal("привет", 0, 1_000, "специалист"))
        assertEquals(1, session.transcript().finals().count { it.text == "привет" })
        assertEquals(1, session.reconnects)
    }

    @Test
    fun stopDoesNotStartAnotherStream() {
        val session = StreamSession()
        session.beginStream(0)
        val decision = session.onDisconnect(stopping = true)
        assertTrue(decision.finished)
        assertFalse(decision.reconnect)
    }

    @Test
    fun hintGenerationDoesNotBlockRecognition() {
        assertFalse(StreamSession().hintsBlockRecognition())
    }

    @Test
    fun tokenIsRefreshedWhenLessThanAMinuteRemains() {
        val session = StreamSession()
        assertTrue(session.tokenNeedsRefresh(expiresAtMillis = 30_000, nowMillis = 0))
        assertFalse(session.tokenNeedsRefresh(expiresAtMillis = 120_000, nowMillis = 0))
    }
}
