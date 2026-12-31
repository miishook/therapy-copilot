package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSegmenterTest {
    @Test
    fun shortAnswerEndsOnPauseAndPartialUpdatesStayUnfinished() {
        val segmenter = LiveSegmenter()
        val speech = FloatArray(3 * 16_000) { 0.2f }
        val pause = FloatArray(16_000) { 0f }
        val first = segmenter.accept(speech)
        assertTrue(first.any { !it.final })
        val done = segmenter.accept(pause)
        val finals = done.filter { it.final }
        assertEquals(1, finals.size)
        assertTrue(finals[0].samples.size >= 3 * 16_000)
        assertEquals(0, segmenter.bufferedSamples())
    }

    @Test
    fun longSpeechIsCutNearTwentySecondsWithoutDroppingTheTail() {
        val segmenter = LiveSegmenter()
        val speech = FloatArray(22 * 16_000) { index -> if (index % 16_000 < 15_000) 0.2f else 0.001f }
        val cuts = segmenter.accept(speech).filter { it.final }
        assertTrue(cuts.isNotEmpty())
        val covered = cuts.sumOf { it.samples.size } + segmenter.bufferedSamples()
        assertEquals(speech.size, covered)
        assertTrue(cuts[0].samples.size in (8 * 16_000)..(20 * 16_000))
    }

    @Test
    fun shortWordPausesStayInsideOnePhrase() {
        val segmenter = LiveSegmenter()
        val word = FloatArray(16_000) { 0.05f }
        val gap = FloatArray(16_000 * 250 / 1000) { 0.001f }
        val cuts = ArrayList<LiveCut>()
        repeat(4) {
            cuts += segmenter.accept(word)
            cuts += segmenter.accept(gap)
        }
        assertTrue(cuts.none { it.final })
        assertTrue(segmenter.bufferedSamples() > 4 * 16_000)
        val pause = FloatArray(16_000 * 650 / 1000) { 0f }
        val finals = segmenter.accept(pause).filter { it.final }
        assertEquals(1, finals.size)
        assertEquals(0L, finals.single().startSample)
    }

    @Test
    fun laterPhraseKeepsItsOwnTimestamp() {
        val segmenter = LiveSegmenter()
        segmenter.accept(FloatArray(2 * 16_000) { 0.05f })
        val first = segmenter.accept(FloatArray(16_000) { 0f }).single { it.final }
        segmenter.accept(FloatArray(2 * 16_000) { 0.05f })
        val second = segmenter.accept(FloatArray(16_000) { 0f }).single { it.final }
        assertEquals(0L, first.startSample)
        assertTrue(second.startSample >= first.samples.size)
    }

    @Test
    fun quietSpeechProducesAPartialAndSilenceDoesNot() {
        val quiet = LiveSegmenter()
        val speech = FloatArray(3 * 16_000) { 0.010f }
        val cuts = quiet.accept(speech)
        assertTrue(cuts.any { !it.final })
        assertTrue(quiet.speechBlocks > 0)
        val silence = LiveSegmenter()
        val hush = FloatArray(4 * 16_000) { 0.001f }
        assertTrue(silence.accept(hush).isEmpty())
        assertEquals(0, silence.speechBlocks)
    }

    @Test
    fun thirtySecondsOfSpeechProducesAPartialBeforeTheEnd() {
        val segmenter = LiveSegmenter()
        var partials = 0
        var finals = 0
        var seen = 0
        val block = FloatArray(512) { 0.2f }
        repeat(30 * 16_000 / block.size) {
            val cuts = segmenter.accept(block)
            partials += cuts.count { !it.final }
            finals += cuts.count { it.final }
            seen += block.size
            if (seen == 5 * 16_000) assertTrue(partials > 0)
        }
        assertTrue(partials > 0)
        assertTrue(finals >= 1)
    }

    @Test
    fun queueKeepsAFixedLimitAndCountsSkippedAudio() {
        val queue = PcmBlockQueue(maxSamples = 8)
        assertTrue(queue.offer(ShortArray(4) { 1 }))
        assertFalse(queue.offer(ShortArray(8) { 2 }))
        assertEquals(4, queue.queuedSamples())
        assertEquals(8, queue.skippedSamples)
        assertEquals(4, queue.poll()?.size)
        assertEquals(0, queue.queuedSamples())
    }
}
