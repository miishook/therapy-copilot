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
