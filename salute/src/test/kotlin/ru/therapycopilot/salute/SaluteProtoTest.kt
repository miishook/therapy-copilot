package ru.therapycopilot.salute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SaluteProtoTest {
    @Test
    fun optionsUseGrpcV2MonoPcm() {
        val bytes = SaluteProto.optionsRequest()
        assertTrue(bytes.isNotEmpty())
        assertEquals("smartspeech.recognition.v2.SmartSpeech/Recognize", SaluteProto.METHOD)
        val audio = SaluteProto.audioRequest(ByteArray(3200))
        assertTrue(audio.size > 3200)
    }

    @Test
    fun partialAndFinalResponsesAreParsed() {
        val partial = SaluteProto.parseResponse(response(eou = false, text = "мне кажется", endSeconds = 1))
        assertFalse(partial.transcription!!.eou)
        assertEquals("мне кажется", partial.transcription!!.text)
        val final = SaluteProto.parseResponse(response(eou = true, text = "Мне кажется.", endSeconds = 2))
        assertTrue(final.transcription!!.eou)
        assertEquals(2_000L, final.transcription!!.processedEndMs)
    }

    private fun response(eou: Boolean, text: String, endSeconds: Int): ByteArray {
        val hypothesis = ByteArrayOutputStream()
        writeBytes(hypothesis, 2, text.toByteArray())
        val transcription = ByteArrayOutputStream()
        writeMessage(transcription, 2, hypothesis.toByteArray())
        if (eou) writeVarintField(transcription, 3, 1)
        val duration = ByteArrayOutputStream()
        writeVarintField(duration, 1, endSeconds)
        writeMessage(transcription, 6, duration.toByteArray())
        val response = ByteArrayOutputStream()
        writeMessage(response, 1, transcription.toByteArray())
        return response.toByteArray()
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Int) {
        writeVarint(out, field shl 3)
        writeVarint(out, value)
    }

    private fun writeMessage(out: ByteArrayOutputStream, field: Int, value: ByteArray) = writeBytes(out, field, value)

    private fun writeBytes(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        writeVarint(out, (field shl 3) or 2)
        writeVarint(out, value.size)
        out.write(value)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var current = value
        while (current >= 0x80) {
            out.write((current and 0x7f) or 0x80)
            current = current ushr 7
        }
        out.write(current)
    }
}
