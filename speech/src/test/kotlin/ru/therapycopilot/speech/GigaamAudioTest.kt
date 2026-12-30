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
}
