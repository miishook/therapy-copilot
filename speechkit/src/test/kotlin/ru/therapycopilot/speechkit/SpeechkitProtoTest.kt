package ru.therapycopilot.speechkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SpeechkitProtoTest {
    @Test
    fun sessionOptionsAndChunkUseApiV3Fields() {
        val options = SpeechkitProto.sessionOptions()
        assertTrue(options.isNotEmpty())
        assertEquals("speechkit.stt.v3.Recognizer/RecognizeStreaming", SpeechkitProto.METHOD)
        val chunk = SpeechkitProto.audioChunk(ByteArray(SpeechkitProto.CHUNK_BYTES))
        assertTrue(chunk.size > SpeechkitProto.CHUNK_BYTES)
        assertEquals(12_800, SpeechkitProto.CHUNK_BYTES)
    }

    @Test
    fun partialFinalAndRefinementAreParsed() {
        val partial = SpeechkitProto.parseResponse(event(field = 4, text = "я думаю", finalIndex = 0))
        assertEquals(EventKind.PARTIAL, partial.kind)
        assertEquals("я думаю", partial.text)
        val final = SpeechkitProto.parseResponse(event(field = 5, text = "я думаю", finalIndex = 3))
        assertEquals(EventKind.FINAL, final.kind)
        assertEquals(3L, final.finalIndex)
        val refined = SpeechkitProto.parseResponse(refinement(3, "Я думаю."))
        assertEquals(EventKind.FINAL_REFINEMENT, refined.kind)
        assertEquals(3L, refined.finalIndex)
        assertEquals("Я думаю.", refined.text)
        val timed = SpeechkitProto.parseResponse(eventWithWords())
        assertEquals(100L, timed.startMs)
        assertEquals(900L, timed.endMs)
        assertTrue(timed.words.isEmpty())
        val spoken = SpeechkitProto.parseResponse(eventWithWordText())
        assertEquals("да", spoken.words.single().text)
        assertEquals(100L, spoken.words.single().startMs)
    }

    private fun eventWithWordText(): ByteArray {
        val word = ByteArrayOutputStream()
        writeBytes(word, 1, "да".toByteArray())
        writeVarint(word, 2, 100)
        writeVarint(word, 3, 900)
        val alternative = ByteArrayOutputStream()
        writeMessage(alternative, 1, word.toByteArray())
        writeBytes(alternative, 2, "да".toByteArray())
        val update = ByteArrayOutputStream()
        writeMessage(update, 1, alternative.toByteArray())
        val response = ByteArrayOutputStream()
        writeMessage(response, 5, update.toByteArray())
        return response.toByteArray()
    }

    private fun eventWithWords(): ByteArray {
        val word = ByteArrayOutputStream()
        writeVarint(word, 2, 100)
        writeVarint(word, 3, 900)
        val alternative = ByteArrayOutputStream()
        writeMessage(alternative, 1, word.toByteArray())
        writeBytes(alternative, 2, "да".toByteArray())
        val update = ByteArrayOutputStream()
        writeMessage(update, 1, alternative.toByteArray())
        val response = ByteArrayOutputStream()
        writeMessage(response, 5, update.toByteArray())
        return response.toByteArray()
    }

    private fun event(field: Int, text: String, finalIndex: Int): ByteArray {
        val alternative = ByteArrayOutputStream()
        writeBytes(alternative, 2, text.toByteArray())
        val update = ByteArrayOutputStream()
        writeMessage(update, 1, alternative.toByteArray())
        val cursors = ByteArrayOutputStream()
        writeVarint(cursors, 5, finalIndex)
        val response = ByteArrayOutputStream()
        writeMessage(response, 2, cursors.toByteArray())
        writeMessage(response, field, update.toByteArray())
        return response.toByteArray()
    }

    private fun refinement(index: Int, text: String): ByteArray {
        val alternative = ByteArrayOutputStream()
        writeBytes(alternative, 2, text.toByteArray())
        val update = ByteArrayOutputStream()
        writeMessage(update, 1, alternative.toByteArray())
        val refinement = ByteArrayOutputStream()
        writeVarint(refinement, 1, index)
        writeMessage(refinement, 2, update.toByteArray())
        val response = ByteArrayOutputStream()
        writeMessage(response, 7, refinement.toByteArray())
        return response.toByteArray()
    }

    private fun writeVarint(out: ByteArrayOutputStream, field: Int, value: Int) {
        writeRaw(out, field shl 3)
        writeRaw(out, value)
    }

    private fun writeMessage(out: ByteArrayOutputStream, field: Int, value: ByteArray) = writeBytes(out, field, value)

    private fun writeBytes(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        writeRaw(out, (field shl 3) or 2)
        writeRaw(out, value.size)
        out.write(value)
    }

    private fun writeRaw(out: ByteArrayOutputStream, value: Int) {
        var current = value
        while (current >= 0x80) {
            out.write((current and 0x7f) or 0x80)
            current = current ushr 7
        }
        out.write(current)
    }
}
