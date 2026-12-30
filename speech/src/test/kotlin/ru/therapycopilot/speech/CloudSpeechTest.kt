package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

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

    private class Rig(val voices: (FloatArray) -> FloatArray? = { null }) {
        val ring = AudioRing()
        val out = ArrayList<SpeechPiece>()
        val cutter = SpeechCutter(ring, voices) { out += it }
        fun feed(n: Int, v: Float = 0.2f) = ring.append(FloatArray(n) { v })
    }

    @Test
    fun longSpeechIsCutWithoutGapsAtQuietSpot() {
        val audio = speech(16_000 * 60)
        audio.fill(0f, 22 * 16_000, 22 * 16_000 + 4_000)
        val points = SpeechCutter.splitPoints(audio)
        assertEquals(0, points.first())
        assertEquals(audio.size, points.last())
        assertTrue(points[1] in 22 * 16_000..22 * 16_000 + 4_000)
        points.zipWithNext().forEach { (x, y) -> assertTrue(y - x in SpeechCutter.MIN..SpeechCutter.MAX) }
    }

    @Test
    fun shortPiecesMergeAndArePadded() {
        val rig = Rig()
        rig.feed(100_000)
        rig.cutter.add(10_000, 26_000, 0)
        rig.cutter.add(30_000, 50_000, 0)
        rig.cutter.tick(false)
        val piece = rig.out.single()
        assertEquals(36_000, piece.speechSamples)
        assertEquals(40_000 + 2 * SpeechCutter.PAD, piece.samples.size)
    }

    @Test
    fun shortLonePieceWaitsThenGoes() {
        val rig = Rig()
        rig.feed(30_000)
        rig.cutter.add(5_000, 18_000, 0)
        rig.cutter.tick(false)
        assertTrue(rig.out.isEmpty())
        rig.feed(10_000)
        rig.cutter.tick(false)
        assertEquals(1, rig.out.size)
    }

    @Test
    fun differentVoicesStayApartWithoutOverlapAndSilenceIsSkipped() {
        val rig = Rig { floatArrayOf(if (it[0] > 0) 1f else 0f, if (it[0] > 0) 0f else 1f) }
        rig.feed(40_000, 0.2f)
        rig.feed(40_000, -0.2f)
        rig.feed(40_000, 0f)
        rig.cutter.add(0, 40_000, 0)
        rig.cutter.add(40_000, 80_000, 0)
        rig.cutter.add(80_000, 120_000, 0)
        rig.cutter.flush()
        assertEquals(listOf(40_000, 44_800), rig.out.map { it.samples.size })
    }

    @Test
    fun phoneTextIsUsedForEveryPiece() {
        val r = SpeechRecognizer(RecognitionProvider { "телефон" }, { false })
        val out = List(3) { r.recognize(speech(32_000)) }
        assertEquals(listOf("телефон", "телефон", "телефон"), out.map { it.text })
        assertEquals(listOf(true, true, true), out.map { it.onPhone })
        assertEquals(listOf(null, null, null), out.map { it.tokens })
    }

    @Test
    fun cancelledPieceIsNotRecognized() {
        var calls = 0
        val r = SpeechRecognizer(RecognitionProvider { calls++; "телефон" }, { false })
        assertEquals("", r.recognize(speech(32_000)) { true }.text)
        assertEquals(0, calls)
    }

    @Test
    fun safetyMarksTheRecognizerAndKeepsPhoneText() {
        val r = SpeechRecognizer(RecognitionProvider { "опасно" }, { it.contains("опасно") })
        val first = r.recognize(speech(32_000))
        assertEquals("опасно", first.text)
        assertTrue(r.safetyLocked)
        assertEquals("опасно", r.recognize(speech(32_000)).text)
    }

    @Test
    fun scorecardCountsInsertedAndRewrittenPhrases() {
        val inserted = RecognitionScorecard.score("я пошёл домой", "я пошёл потом быстро домой")
        assertEquals(1, inserted.insertedPhrases)
        val rewritten = RecognitionScorecard.score(
            "сегодня утром я открыл окно и поставил чайник.",
            "вчера вечером мы закрыли дверь и выключили свет.",
        )
        assertEquals(1, rewritten.rewrittenPhrases)
        assertEquals(0, RecognitionScorecard.score("я открыл окно", "я открыл окно").rewrittenPhrases)
    }

    @Test
    fun workingRecognizerIsThePhone() {
        assertEquals(RecognitionCatalog.PHONE, RecognitionCatalog.working.id)
    }

    @Test
    fun comparisonScoresTheReadPrefix() {
        val runs = listOf(ComparisonRun("a", "а б в г д"), ComparisonRun("b", "а б в г"))
        val (scored, used) = SpeechComparison.score("а б в г д е ж з", runs, true)
        assertEquals(5, used)
        assertEquals(0.2, scored[1].errorRate!!, 1e-9)
    }
}
