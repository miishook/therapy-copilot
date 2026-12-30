package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class GigaamAudioTest {
    @Test
    fun stereo24Bit48kBecomes16kMonoWithoutDroppingDuration() {
        val frames = 4_800
        val wav = wav24Stereo(frames)
        val reader = WavPcmReader(ByteArrayInputStream(wav))
        assertEquals(2, reader.format.channels)
        assertEquals(48_000, reader.format.sampleRate)
        assertEquals(24, reader.format.bits)
        var samples = 0
        while (true) {
            val part = reader.read16k(512) ?: break
            samples += part.size
        }
        val expected = frames * 16_000 / 48_000
        assertTrue(samples in (expected - 2)..(expected + 2))
    }

    @Test
    fun long48kFileConvertsInBoundedTimeAndKeepsSpeechBand() {
        val frames = 48_000 * 8
        val wav = toneWav(frames, 48_000, 1_000.0)
        val started = System.nanoTime()
        val reader = WavPcmReader(ByteArrayInputStream(wav))
        val converted = ArrayList<Float>()
        while (true) {
            val part = reader.read16k(1_024) ?: break
            for (sample in part) converted += sample
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("conversion took ${elapsedMs}ms", elapsedMs < 4_000)
        assertTrue(converted.size in (16_000 * 8 - 4)..(16_000 * 8 + 4))
        val speech = bandEnergy(converted, 1_000.0)
        val alias = bandEnergy(WavPcmReader(ByteArrayInputStream(toneWav(frames, 48_000, 12_000.0))).let { source ->
            val out = ArrayList<Float>()
            while (true) {
                val part = source.read16k(1_024) ?: break
                for (sample in part) out += sample
            }
            out
        }, 4_000.0)
        assertTrue("speech=$speech alias=$alias", speech > alias * 8)
    }

    @Test
    fun chunksCoverTheSignalWithoutGapsOrDuplicates() {
        val chunker = SpeechChunker()
        val source = FloatArray(16_000 * 25) { index -> if (index % 16_000 < 15_200) 0.2f else 0.001f }
        val chunks = chunker.accept(source).toMutableList()
        chunker.finish()?.let { chunks += it }
        var cursor = 0L
        var total = 0
        for (chunk in chunks) {
            assertEquals(cursor, chunk.startSample)
            cursor += chunk.samples.size
            total += chunk.samples.size
        }
        assertEquals(source.size, total)
        assertTrue(chunks.size >= 2)
    }

    private fun wav24Stereo(frames: Int): ByteArray {
        val data = ByteArrayOutputStream()
        repeat(frames) {
            repeat(2) {
                data.write(0)
                data.write(0x10)
                data.write(0)
            }
        }
        val pcm = data.toByteArray()
        val header = ByteArrayOutputStream()
        fun ascii(text: String) = header.write(text.toByteArray())
        fun le16(value: Int) { header.write(value and 0xff); header.write((value shr 8) and 0xff) }
        fun le32(value: Int) { le16(value and 0xffff); le16((value shr 16) and 0xffff) }
        ascii("RIFF"); le32(36 + pcm.size); ascii("WAVE"); ascii("fmt "); le32(16)
        le16(1); le16(2); le32(48_000); le32(48_000 * 6); le16(6); le16(24)
        ascii("data"); le32(pcm.size); header.write(pcm)
        return header.toByteArray()
    }

    private fun toneWav(frames: Int, rate: Int, hz: Double): ByteArray {
        val pcm = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val value = (kotlin.math.sin(2.0 * Math.PI * hz * i / rate) * 16_000).toInt()
            pcm[i * 2] = (value and 0xff).toByte()
            pcm[i * 2 + 1] = (value shr 8).toByte()
        }
        val header = ByteArrayOutputStream()
        fun ascii(text: String) = header.write(text.toByteArray())
        fun le16(value: Int) { header.write(value and 0xff); header.write((value shr 8) and 0xff) }
        fun le32(value: Int) { le16(value and 0xffff); le16((value shr 16) and 0xffff) }
        ascii("RIFF"); le32(36 + pcm.size); ascii("WAVE"); ascii("fmt "); le32(16)
        le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
        ascii("data"); le32(pcm.size); header.write(pcm)
        return header.toByteArray()
    }

    private fun bandEnergy(samples: List<Float>, hz: Double): Double {
        var re = 0.0
        var im = 0.0
        val step = 4
        var count = 0
        var i = 800
        while (i < samples.size - 800) {
            val angle = 2.0 * Math.PI * hz * i / 16_000.0
            re += samples[i] * kotlin.math.cos(angle)
            im += samples[i] * kotlin.math.sin(angle)
            count += 1
            i += step
        }
        return if (count == 0) 0.0 else (re * re + im * im) / count
    }
}
