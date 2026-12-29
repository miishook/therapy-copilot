package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CloudSpeechTest {
    private fun speech(seconds: Int) = FloatArray(seconds * 16_000) { if (it % 2 == 0) 0.2f else -0.2f }
    private var clock = 0L
    private val router = CloudSpeechRouter({ clock }, { it.contains("опасно") })

    @Test
    fun wavIs16kMono16Bit() {
        val wav = Wav.encode(floatArrayOf(0.5f, -1f))
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(1, b.getShort(20).toInt())
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(16_000, b.getInt(24))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(4, b.getInt(40))
        assertEquals(16384, b.getShort(44).toInt())
        assertEquals(-32768, b.getShort(46).toInt())
    }

    @Test
    fun onlySpeechFromTwoSecondsGoesToCloud() {
        val never: (ByteArray) -> String = { throw AssertionError("sent") }
        assertEquals("l", router.recognize(RecognitionMode.PHONE, speech(3), { "l" }, never).text)
        assertEquals("l", router.recognize(RecognitionMode.GIGACHAT, speech(1), { "l" }, never).text)
        assertEquals("l", router.recognize(RecognitionMode.GIGACHAT, FloatArray(48_000), { "l" }, never).text)
        assertEquals("c", router.recognize(RecognitionMode.GIGACHAT, speech(2), { "l" }) { "c" }.text)
    }

    @Test
    fun longPieceIsSplitAndWiped() {
        val sizes = ArrayList<Int>()
        val seen = ArrayList<ByteArray>()
        val text = CloudPieces.send(speech(30)) { sizes += (it.size - 44) / 2; seen += it; "a" }
        assertEquals(listOf(240_000, 240_000), sizes)
        assertEquals("a a", text)
        assertTrue(seen.all { wav -> wav.all { it == 0.toByte() } })
    }

    @Test
    fun errorFallsBackAndRetriesLater() {
        val failed = router.recognize(RecognitionMode.DEEPSEEK, speech(3), { "l" }) { throw CloudSpeechException("Нет связи.") }
        assertEquals(Recognized("l", "Нет связи. Распознаёт телефон."), failed)
        assertEquals("l", router.recognize(RecognitionMode.DEEPSEEK, speech(3), { "l" }) { "c" }.text)
        clock += CloudSpeechRouter.COOLDOWN_MS
        assertEquals(Recognized("c"), router.recognize(RecognitionMode.DEEPSEEK, speech(3), { "l" }) { "c" })
    }

    @Test
    fun safetyStopsSending() {
        val never: (ByteArray) -> String = { throw AssertionError("sent") }
        router.recognize(RecognitionMode.GIGACHAT, speech(3), { "опасно" }, never)
        assertEquals("l", router.recognize(RecognitionMode.GIGACHAT, speech(3), { "l" }, never).text)
    }

    @Test
    fun comparisonScoresAllRuns() {
        var t = 0L
        val pieces = listOf(speech(2), speech(2))
        val good = SpeechComparison.run(RecognitionMode.PHONE, pieces, { t }, { false }) { t += 500; "раз два" }
        val bad = SpeechComparison.run(RecognitionMode.GIGACHAT, pieces, { t }, { false }) { throw CloudSpeechException("сбой") }
        val (scored, used) = SpeechComparison.score("Раз, два! Раз три", listOf(good, bad), false)
        assertEquals(4, used)
        assertEquals(0.25, scored[0].errorRate!!, 1e-9)
        assertEquals(500, scored[0].averageMs)
        assertNull(scored[1].errorRate)
    }

    @Test
    fun unfinishedReadingIsScoredOnTheSamePrefix() {
        val ref = "а б в г д е ж з"
        val runs = listOf(ComparisonRun(RecognitionMode.PHONE, "а б в г д"), ComparisonRun(RecognitionMode.DEEPSEEK, "а б в г"))
        val (scored, used) = SpeechComparison.score(ref, runs, true)
        assertEquals(5, used)
        assertEquals(0.2, scored[1].errorRate!!, 1e-9)
    }

    @Test
    fun scriptFitsAMinute() {
        assertTrue(WordErrorRate.normalize(ComparisonScript.text).size in 110..150)
        assertFalse(ComparisonScript.text.any { it.isDigit() || it == '-' })
    }
}
