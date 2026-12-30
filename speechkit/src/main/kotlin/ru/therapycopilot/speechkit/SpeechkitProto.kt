package ru.therapycopilot.speechkit

import java.io.ByteArrayOutputStream

/**
 * Wire format of yandex/cloud/ai/stt/v3 from yandex-cloud/cloudapi.
 * First request is session_options. Later requests are audio chunks.
 */
object SpeechkitProto {
    const val HOST = "stt.api.cloud.yandex.net"
    const val PORT = 443
    const val METHOD = "speechkit.stt.v3.Recognizer/RecognizeStreaming"
    const val MODEL = "general"
    const val FULL_DATA_MODEL = "general:rc"
    const val LANGUAGE = "ru-RU"
    const val SAMPLE_RATE = 16_000
    const val CHUNK_BYTES = 12_800 // 400 ms of 16 kHz 16-bit mono
    const val FULL_DATA_SECONDS = 120
    const val LIVE_NORMALIZATION = true
    const val LIVE_LITERATURE = true
    const val LIVE_EOU = "DEFAULT"

    fun sessionOptions(): ByteArray {
        val raw = ByteArrayOutputStream()
        writeVarintField(raw, 1, 1) // LINEAR16_PCM
        writeVarintField(raw, 2, SAMPLE_RATE)
        writeVarintField(raw, 3, 1)
        val format = ByteArrayOutputStream()
        writeMessage(format, 1, raw.toByteArray())
        val normalization = ByteArrayOutputStream()
        writeVarintField(normalization, 1, if (LIVE_NORMALIZATION) 1 else 2)
        writeVarintField(normalization, 3, if (LIVE_LITERATURE) 1 else 0)
        val language = ByteArrayOutputStream()
        writeVarintField(language, 1, 1) // WHITELIST
        writeString(language, 2, LANGUAGE)
        val model = ByteArrayOutputStream()
        writeString(model, 1, MODEL)
        writeMessage(model, 2, format.toByteArray())
        writeMessage(model, 3, normalization.toByteArray())
        writeMessage(model, 4, language.toByteArray())
        writeVarintField(model, 5, 1) // REAL_TIME
        return sessionRequest(model)
    }

    /** FULL_DATA streaming with speaker labels. Live REAL_TIME options stay unchanged. */
    fun fullDataSessionOptions(): ByteArray {
        val container = ByteArrayOutputStream()
        writeVarintField(container, 1, 1) // WAV
        val format = ByteArrayOutputStream()
        writeMessage(format, 2, container.toByteArray())
        val normalization = ByteArrayOutputStream()
        writeVarintField(normalization, 1, 1) // TEXT_NORMALIZATION_ENABLED
        writeVarintField(normalization, 3, 1) // literature_text
        val language = ByteArrayOutputStream()
        writeVarintField(language, 1, 1)
        writeString(language, 2, LANGUAGE)
        val model = ByteArrayOutputStream()
        writeString(model, 1, FULL_DATA_MODEL)
        writeMessage(model, 2, format.toByteArray())
        writeMessage(model, 3, normalization.toByteArray())
        writeMessage(model, 4, language.toByteArray())
        writeVarintField(model, 5, 2) // FULL_DATA
        return sessionRequest(model, speakerLabeling = true)
    }

    private fun sessionRequest(model: ByteArrayOutputStream, speakerLabeling: Boolean = false): ByteArray {
        val eou = ByteArrayOutputStream()
        writeVarintField(eou, 1, 1) // DEFAULT
        val classifier = ByteArrayOutputStream()
        writeMessage(classifier, 1, eou.toByteArray())
        val options = ByteArrayOutputStream()
        writeMessage(options, 1, model.toByteArray())
        writeMessage(options, 2, classifier.toByteArray())
        if (speakerLabeling) {
            val labeling = ByteArrayOutputStream()
            writeVarintField(labeling, 1, 1) // SPEAKER_LABELING_ENABLED
            writeMessage(options, 5, labeling.toByteArray())
        }
        val request = ByteArrayOutputStream()
        writeMessage(request, 1, options.toByteArray())
        return request.toByteArray()
    }

    fun audioChunk(pcm: ByteArray): ByteArray {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0)
        val chunk = ByteArrayOutputStream()
        writeBytes(chunk, 1, pcm)
        val request = ByteArrayOutputStream()
        writeMessage(request, 2, chunk.toByteArray())
        return request.toByteArray()
    }

    fun parseResponse(bytes: ByteArray): SpeechkitEvent {
        val reader = ProtoReader(bytes)
        var cursors = AudioCursors()
        var kind = EventKind.OTHER
        var text = ""
        var startMs = 0L
        var endMs = 0L
        var finalIndex = -1L
        var words = emptyList<SpeechkitWord>()
        var channelTag = ""
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                2 -> cursors = parseCursors(reader.readBytes())
                9 -> channelTag = reader.readBytes().toString(Charsets.UTF_8)
                4 -> {
                    val parsed = parseAlternatives(reader.readBytes())
                    kind = EventKind.PARTIAL
                    text = parsed.text
                    startMs = parsed.startMs
                    endMs = parsed.endMs
                    if (channelTag.isEmpty()) channelTag = parsed.channelTag
                }
                5 -> {
                    val parsed = parseAlternatives(reader.readBytes())
                    kind = EventKind.FINAL
                    text = parsed.text
                    startMs = parsed.startMs
                    endMs = parsed.endMs
                    words = parsed.words
                    if (channelTag.isEmpty()) channelTag = parsed.channelTag
                }
                7 -> {
                    val refinement = parseRefinement(reader.readBytes())
                    kind = EventKind.FINAL_REFINEMENT
                    text = refinement.text
                    finalIndex = refinement.index
                    if (channelTag.isEmpty()) channelTag = refinement.channelTag
                }
                8 -> {
                    kind = EventKind.STATUS
                    reader.skip(tag and 7)
                }
                else -> reader.skip(tag and 7)
            }
        }
        if (kind == EventKind.FINAL && finalIndex < 0) finalIndex = cursors.finalIndex
        return SpeechkitEvent(kind, text, startMs, endMs, finalIndex, cursors, words, channelTag)
    }

    private fun parseCursors(bytes: ByteArray): AudioCursors {
        val reader = ProtoReader(bytes)
        var received = 0L
        var partial = 0L
        var finalTime = 0L
        var finalIndex = 0L
        var eou = 0L
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> received = reader.readVarint()
                3 -> partial = reader.readVarint()
                4 -> finalTime = reader.readVarint()
                5 -> finalIndex = reader.readVarint()
                6 -> eou = reader.readVarint()
                else -> reader.skip(tag and 7)
            }
        }
        return AudioCursors(received, partial, finalTime, finalIndex, eou)
    }

    private fun parseAlternatives(bytes: ByteArray): ParsedText {
        val reader = ProtoReader(bytes)
        var text = ""
        var start = 0L
        var end = 0L
        var words = emptyList<SpeechkitWord>()
        var channelTag = ""
        while (reader.hasMore()) {
            val tag = reader.readTag()
            if (tag ushr 3 == 1) {
                val alternative = parseAlternative(reader.readBytes())
                if (text.isEmpty()) {
                    text = alternative.text
                    start = alternative.startMs
                    end = alternative.endMs
                    words = alternative.words
                }
            } else if (tag ushr 3 == 2) {
                channelTag = reader.readBytes().toString(Charsets.UTF_8)
            } else {
                reader.skip(tag and 7)
            }
        }
        return ParsedText(text, start, end, words, channelTag)
    }

    private fun parseAlternative(bytes: ByteArray): ParsedText {
        val reader = ProtoReader(bytes)
        var text = ""
        var start = 0L
        var end = 0L
        var wordStart = -1L
        var wordEnd = 0L
        val words = ArrayList<SpeechkitWord>()
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> {
                    val word = parseWord(reader.readBytes())
                    words += word
                    if (wordStart < 0) wordStart = word.startMs
                    if (word.endMs > wordEnd) wordEnd = word.endMs
                }
                2 -> text = reader.readBytes().toString(Charsets.UTF_8)
                3 -> start = reader.readVarint()
                4 -> end = reader.readVarint()
                else -> reader.skip(tag and 7)
            }
        }
        if (end <= start && wordStart >= 0 && wordEnd > wordStart) {
            start = wordStart
            end = wordEnd
        }
        return ParsedText(text, start, end, words.filter { it.text.isNotBlank() && it.endMs > it.startMs })
    }

    private fun parseWord(bytes: ByteArray): SpeechkitWord {
        val reader = ProtoReader(bytes)
        var text = ""
        var start = 0L
        var end = 0L
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> text = reader.readBytes().toString(Charsets.UTF_8)
                2 -> start = reader.readVarint()
                3 -> end = reader.readVarint()
                else -> reader.skip(tag and 7)
            }
        }
        return SpeechkitWord(text, start, end)
    }

    private fun parseRefinement(bytes: ByteArray): ParsedRefinement {
        val reader = ProtoReader(bytes)
        var index = -1L
        var text = ""
        var channelTag = ""
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> index = reader.readVarint()
                2 -> {
                    val parsed = parseAlternatives(reader.readBytes())
                    text = parsed.text
                    channelTag = parsed.channelTag
                }
                else -> reader.skip(tag and 7)
            }
        }
        return ParsedRefinement(text, index, channelTag)
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Int) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value.toLong() and 0xffffffffL)
    }

    private fun writeString(out: ByteArrayOutputStream, field: Int, value: String) {
        writeBytes(out, field, value.toByteArray(Charsets.UTF_8))
    }

    private fun writeMessage(out: ByteArrayOutputStream, field: Int, value: ByteArray) = writeBytes(out, field, value)

    private fun writeBytes(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, value.size.toLong())
        out.write(value)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var current = value
        while (current >= 0x80) {
            out.write(((current and 0x7f) or 0x80).toInt())
            current = current ushr 7
        }
        out.write(current.toInt())
    }
}

enum class EventKind { PARTIAL, FINAL, FINAL_REFINEMENT, STATUS, OTHER }

data class AudioCursors(
    val receivedDataMs: Long = 0,
    val partialTimeMs: Long = 0,
    val finalTimeMs: Long = 0,
    val finalIndex: Long = 0,
    val eouTimeMs: Long = 0,
)

data class SpeechkitWord(val text: String, val startMs: Long, val endMs: Long)

data class SpeechkitEvent(
    val kind: EventKind,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val finalIndex: Long,
    val cursors: AudioCursors,
    val words: List<SpeechkitWord> = emptyList(),
    val channelTag: String = "",
)

private data class ParsedText(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val words: List<SpeechkitWord> = emptyList(),
    val channelTag: String = "",
)

private data class ParsedRefinement(val text: String, val index: Long, val channelTag: String)

private class ProtoReader(private val bytes: ByteArray) {
    private var index = 0
    fun hasMore(): Boolean = index < bytes.size
    fun readTag(): Int = readVarint().toInt()
    fun readVarint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val next = bytes[index++].toInt() and 0xff
            result = result or ((next and 0x7f).toLong() shl shift)
            if (next and 0x80 == 0) return result
            shift += 7
        }
    }
    fun readBytes(): ByteArray {
        val size = readVarint().toInt()
        val slice = bytes.copyOfRange(index, index + size)
        index += size
        return slice
    }
    fun skip(wire: Int) {
        when (wire) {
            0 -> readVarint()
            1 -> index += 8
            2 -> readBytes()
            5 -> index += 4
            else -> error("proto")
        }
    }
}
