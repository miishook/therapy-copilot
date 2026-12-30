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
        val one = SpeechkitProto.parseResponse(eventWithChannel("0"))
        assertEquals("0", one.channelTag)
        val two = SpeechkitProto.parseResponse(eventWithChannel("1"))
        assertEquals("1", two.channelTag)
        val options = SpeechkitProto.fullDataSessionOptions()
        val decoded = decodeOptions(options)
        assertEquals("general:rc", decoded.model)
        assertEquals(2, decoded.processing)
        assertEquals(1, decoded.speakerLabeling)
        assertEquals(1, decoded.wav)
        val live = decodeOptions(SpeechkitProto.sessionOptions())
        assertEquals("general", live.model)
        assertEquals(1, live.processing)
        assertEquals(0, live.speakerLabeling)
        assertEquals(1, live.literature)
    }

    @Test
    fun missingZeroFinalIndexStillRefinesFirstUtterance() {
        val parsed = SpeechkitProto.parseResponse(refinementWithoutIndex("Привет."))
        assertEquals(EventKind.FINAL_REFINEMENT, parsed.kind)
        assertEquals(0L, parsed.finalIndex)
        assertEquals("Привет.", parsed.text)
        val live = ru.therapycopilot.speech.LiveTranscript()
        live.showFinal("s1", 0, 0, 16_000, "неясно", "привет")
        live.showFinal("s1", 1, 16_000, 32_000, "неясно", "вторая")
        assertTrue(live.refine("s1", parsed.finalIndex, parsed.text))
        assertEquals("Привет.", live.finals()[0].text)
        assertEquals("вторая", live.finals()[1].text)
        live.restore(live.finals(), 32_000)
        assertTrue(live.refine("s1", 0, "Привет."))
        live.showFinal("s2", 0, 32_000, 48_000, "неясно", "новый поток")
        assertTrue(live.refine("s2", 0, "Новый поток."))
        assertEquals("Привет.", live.finals().first { it.id.startsWith("s1-0") }.text)
        assertEquals("Новый поток.", live.finals().last().text)
    }

    @Test
    fun sameFinalIndexKeepsDifferentSpeakersAndDropsExactRepeat() {
        val phrases = FullDataRecognizer.phrases(
            listOf(
                SpeechkitEvent(EventKind.FINAL, "один", 0, 400, 0, AudioCursors(), channelTag = "0"),
                SpeechkitEvent(EventKind.FINAL, "два", 500, 900, 0, AudioCursors(), channelTag = "1"),
                SpeechkitEvent(EventKind.FINAL, "один", 0, 400, 0, AudioCursors(), channelTag = "0"),
                SpeechkitEvent(EventKind.FINAL_REFINEMENT, "Один.", 0, 0, 0, AudioCursors(), channelTag = "0"),
            ),
        )
        assertEquals(2, phrases.size)
        assertEquals("Один.", phrases.first { it.channelTag == "0" }.text)
        assertEquals("два", phrases.first { it.channelTag == "1" }.text)
    }

    @Test
    fun oneAndTwoChannelTagsStaySeparate() {
        val phrases = FullDataRecognizer.phrases(
            listOf(
                SpeechkitEvent(EventKind.FINAL, "первая", 0, 800, 1, AudioCursors(), channelTag = "0"),
                SpeechkitEvent(EventKind.FINAL, "вторая", 900, 1600, 2, AudioCursors(), channelTag = "1"),
            ),
        )
        assertEquals(listOf("0", "1"), FullDataSpeakers.uniqueTags(phrases))
        val single = FullDataRecognizer.phrases(
            listOf(SpeechkitEvent(EventKind.FINAL, "одна", 0, 800, 1, AudioCursors(), channelTag = "0")),
        )
        assertEquals(listOf("0"), FullDataSpeakers.uniqueTags(single))
        val wav = PcmWav.wrap(ByteArray(3200))
        val info = PcmWav.inspect(wav)
        assertTrue(info.riff && info.pcm)
        assertEquals(1, info.channels)
        assertEquals(16_000, info.sampleRate)
        assertEquals(100L, info.durationMs)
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

    private data class DecodedOptions(val model: String, val processing: Int, val speakerLabeling: Int, val wav: Int, val literature: Int)

    private fun decodeOptions(request: ByteArray): DecodedOptions {
        val options = messageField(request, 1)
        val model = messageField(options, 1)
        val labeling = messageField(options, 5)
        val format = messageField(model, 2)
        val container = messageField(format, 2)
        val normalization = messageField(model, 3)
        return DecodedOptions(
            model = stringField(model, 1),
            processing = varintField(model, 5),
            speakerLabeling = if (labeling.isEmpty()) 0 else varintField(labeling, 1),
            wav = if (container.isEmpty()) 0 else varintField(container, 1),
            literature = if (normalization.isEmpty()) 0 else varintField(normalization, 3),
        )
    }

    private fun messageField(bytes: ByteArray, field: Int): ByteArray {
        var index = 0
        while (index < bytes.size) {
            val tag = readVarint(bytes, index)
            index = tag.second
            val number = tag.first ushr 3
            val wire = tag.first and 7
            if (wire == 2) {
                val size = readVarint(bytes, index)
                index = size.second
                val slice = bytes.copyOfRange(index, index + size.first)
                index += size.first
                if (number == field) return slice
            } else if (wire == 0) {
                index = readVarint(bytes, index).second
            } else error("wire")
        }
        return ByteArray(0)
    }

    private fun stringField(bytes: ByteArray, field: Int): String = messageField(bytes, field).toString(Charsets.UTF_8)

    private fun varintField(bytes: ByteArray, field: Int): Int {
        var index = 0
        while (index < bytes.size) {
            val tag = readVarint(bytes, index)
            index = tag.second
            val number = tag.first ushr 3
            val wire = tag.first and 7
            if (wire == 0) {
                val value = readVarint(bytes, index)
                index = value.second
                if (number == field) return value.first
            } else if (wire == 2) {
                val size = readVarint(bytes, index)
                index = size.second + size.first
            } else error("wire")
        }
        return 0
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Int, Int> {
        var shift = 0
        var result = 0
        var index = start
        while (true) {
            val next = bytes[index++].toInt() and 0xff
            result = result or ((next and 0x7f) shl shift)
            if (next and 0x80 == 0) return result to index
            shift += 7
        }
    }

    private fun eventWithChannel(tag: String): ByteArray {
        val response = ByteArrayOutputStream()
        response.write(event(field = 5, text = "фраза", finalIndex = 1))
        writeBytes(response, 9, tag.toByteArray())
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

    private fun refinementWithoutIndex(text: String): ByteArray {
        val alternative = ByteArrayOutputStream()
        writeBytes(alternative, 2, text.toByteArray())
        val update = ByteArrayOutputStream()
        writeMessage(update, 1, alternative.toByteArray())
        val refinement = ByteArrayOutputStream()
        writeMessage(refinement, 2, update.toByteArray())
        val response = ByteArrayOutputStream()
        writeMessage(response, 7, refinement.toByteArray())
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
