package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

class CloudSpeechTest {
    private fun speech(samples: Int) = FloatArray(samples) { if (it % 2 == 0) 0.2f else -0.2f }

    @Test
    fun wavIs16kMono16Bit() {
        val wav = Wav.encode(floatArrayOf(0.5f, -1f))
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.size)
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(16_000, b.getInt(24))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(-32768, b.getShort(46).toInt())
    }

    @Test
    fun longSpeechIsCutWithoutGapsAndWithinLimits() {
        val audio = speech(16_000 * 70)
        for (i in 16_000 * 31 until 16_000 * 31 + 800) audio[i] = 0f
        val cuts = RecognitionCuts.cut(audio, RecognitionCuts.PAD, audio.size - RecognitionCuts.PAD)
        assertTrue(cuts.size >= 3)
        // Cuts are consecutive: each starts where the previous ended, measured by core length.
        var absolute = RecognitionCuts.PAD
        for (cut in cuts) {
            assertTrue(cut.from <= RecognitionCuts.PAD)
            absolute += cut.to - cut.from
            assertTrue(cut.samples.size <= RecognitionCuts.MAX_PIECE)
            assertTrue(cut.to - cut.from >= RecognitionCuts.MIN_PIECE)
        }
        assertEquals(audio.size - RecognitionCuts.PAD, absolute)
    }

    @Test
    fun shortPiecesGetSilencePadding() {
        val cut = RecognitionCuts.Cut(speech(10_000), 0, 10_000)
        assertEquals(RecognitionCuts.MIN_PIECE, RecognitionCuts.padded(cut).size)
    }

    @Test
    fun joinerMergesUntilTwoSeconds() {
        val ranges = ArrayList<Pair<Long, Long>>()
        val joiner = ShortJoiner { from, to, _ -> ranges += from to to }
        joiner.add(0, 16_000, 0)
        joiner.add(20_000, 16_000, 0)
        assertEquals(listOf(0L to 36_000L), ranges)
        joiner.add(100_000, 8_000, 0)
        joiner.add(112_000, 8_000, 0)
        assertEquals(listOf(0L to 36_000L), ranges)
        joiner.add(200_000, 40_000, 0)
        assertEquals(100_000L to 120_000L, ranges[1])
        joiner.flush()
        assertEquals(3, ranges.size)
        assertEquals(200_000L to 240_000L, ranges.last())
    }

    private fun collect(recognizer: SpeechRecognizer, pieces: Int): List<Spoken> {
        val out = Collections.synchronizedList(ArrayList<Spoken>())
        repeat(pieces) { recognizer.submit(speech(32_000), 0, settle = {}) { out += it } }
        recognizer.finish()
        return out
    }

    @Test
    fun cloudTextIsUsedAndFailuresFallBackInOrder() {
        var calls = 0
        val recognizer = CloudRecognizer({ 0L }, { "local" }, { false }, { calls++; if (calls == 2) throw CloudSpeechException("нет сети") else CloudRecognizer.CloudText("cloud $calls", 10) })
        val out = collect(recognizer, 3)
        assertEquals(listOf("cloud 1", "local", "cloud 3"), out.map { it.text })
        assertEquals(listOf(false, true, false), out.map { it.onPhone })
        assertEquals("нет сети", out[1].reason)
        assertEquals(10, out[0].tokens)
    }

    @Test
    fun slowCloudFallsBackAfterTimeout() {
        val recognizer = CloudRecognizer({ System.currentTimeMillis() }, { "local" }, { false }, { Thread.sleep(5_000); CloudRecognizer.CloudText("late", 1) }, timeoutMs = 300)
        val started = System.currentTimeMillis()
        val out = collect(recognizer, 1)
        assertTrue(System.currentTimeMillis() - started < 2_000)
        assertEquals("local", out.single().text)
        assertTrue(out.single().reason.contains("10 секунд"))
    }

    @Test
    fun safetyStopsSending() {
        var sent = 0
        val recognizer = CloudRecognizer({ 0L }, { "опасно" }, { it.contains("опасно") }, { sent++; CloudRecognizer.CloudText("x", 1) })
        val out = collect(recognizer, 2)
        assertEquals(0, sent)
        assertTrue(out.all { it.onPhone })
        assertFalse(out[1].reason.isEmpty())
    }

    @Test
    fun comparisonScoresTheReadPrefix() {
        val runs = listOf(ComparisonRun("a", "а б в г д"), ComparisonRun("b", "а б в г"))
        val (scored, used) = SpeechComparison.score("а б в г д е ж з", runs, true)
        assertEquals(5, used)
        assertEquals(0.2, scored[1].errorRate!!, 1e-9)
    }
}
