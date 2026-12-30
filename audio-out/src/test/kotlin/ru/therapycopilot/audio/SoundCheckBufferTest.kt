package ru.therapycopilot.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundCheckBufferTest {
    @Test
    fun holdsTwentySecondsAt16kHz() {
        assertEquals(320_000, SoundCheckBuffer().capacity)
    }

    @Test
    fun stopsAtCapacity() {
        val buffer = SoundCheckBuffer(3)
        buffer.append(shortArrayOf(1, 2), 2, 1)
        assertFalse(buffer.full)
        buffer.append(shortArrayOf(3, 4), 2, 1)
        assertTrue(buffer.full)
        assertArrayEquals(shortArrayOf(1, 2, 3), buffer.samples)
    }

    @Test
    fun mixesStereoToMono() {
        val buffer = SoundCheckBuffer(4)
        buffer.append(shortArrayOf(100, 300, -50, -150), 4, 2)
        assertEquals(2, buffer.size)
        assertEquals(200.toShort(), buffer.samples[0])
        assertEquals((-100).toShort(), buffer.samples[1])
    }

    @Test
    fun clearWipesAudio() {
        val buffer = SoundCheckBuffer(2)
        buffer.append(shortArrayOf(500, -500), 2, 1)
        buffer.clear()
        assertEquals(0, buffer.size)
        assertArrayEquals(shortArrayOf(0, 0), buffer.samples)
    }

    @Test
    fun measuresLevel() {
        val buffer = SoundCheckBuffer(4)
        buffer.append(shortArrayOf(0, 0), 2, 1)
        assertNull(buffer.level().peakDb)
        buffer.clear()
        buffer.append(shortArrayOf(16384, -16384), 2, 1)
        assertEquals(-6.02, buffer.level().peakDb!!, 0.01)
        assertEquals(-6.02, buffer.level().averageDb!!, 0.01)
        buffer.append(shortArrayOf(Short.MAX_VALUE), 1, 1)
        assertEquals(1, buffer.level().clipped)
    }
}
