package ru.therapycopilot.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmWindowTest {
    @Test
    fun unsentAudioStaysWhenOlderAudioIsForgotten() {
        val window = PcmWindow(maxSamples = 8)
        window.append(ByteArray(8) { 1 })
        window.append(ByteArray(8) { 2 })
        window.forgetBefore(4)
        assertEquals(4L, window.startSample())
        assertArrayEquals(ByteArray(8) { 2 }, window.read(4, 16))
        assertNull(window.read(0, 2))
    }

    @Test
    fun slowSenderDoesNotDropQueuedAudio() {
        val window = PcmWindow(maxSamples = 4)
        window.append(ByteArray(20) { 3 })
        assertTrue(window.overLimit())
        assertEquals(10, window.queuedSamples())
        assertFalse(window.read(0, 4) == null)
    }

    @Test
    fun silenceDoesNotCountAsRecognitionLag() {
        assertEquals(0, StreamLag.recognitionLagSeconds(48_000, 48_000))
        assertEquals(2, StreamLag.recognitionLagSeconds(48_000, 16_000))
        assertEquals(1, StreamLag.unsentSeconds(32_000, 16_000))
    }
}
