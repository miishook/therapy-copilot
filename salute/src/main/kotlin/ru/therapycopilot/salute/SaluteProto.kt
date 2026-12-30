package ru.therapycopilot.salute

import java.io.ByteArrayOutputStream

/**
 * Wire format of recognition/v2/recognitionv2.proto from salute-developers/salute-speech.
 * Field numbers follow that file. gRPC v1 is not used.
 */
object SaluteProto {
    const val METHOD = "smartspeech.recognition.v2.SmartSpeech/Recognize"
    const val HOST = "smartspeech.sber.ru"
    const val PORT = 443

    fun optionsRequest(): ByteArray {
        val options = ByteArrayOutputStream()
        writeVarintField(options, 1, 1) // PCM_S16LE
        writeVarintField(options, 2, 16_000)
        writeVarintField(options, 3, 1)
        writeString(options, 4, "ru-RU")
        writeMessage(options, 6, optionalBool(true))
        writeMessage(options, 7, optionalBool(true))
        writeVarintField(options, 8, 1)
        writeMessage(options, 9, durationSeconds(20))
        writeMessage(options, 10, durationSeconds(20))
        val hints = ByteArrayOutputStream()
        writeMessage(hints, 3, durationSeconds(1))
        writeMessage(options, 11, hints.toByteArray())
        val normalization = ByteArrayOutputStream()
        writeMessage(normalization, 1, optionalBool(true))
        writeMessage(normalization, 3, optionalBool(true))
        writeMessage(normalization, 4, optionalBool(true))
        writeMessage(normalization, 5, optionalBool(true))
        writeMessage(options, 13, normalization.toByteArray())
        val request = ByteArrayOutputStream()
        writeMessage(request, 1, options.toByteArray())
        return request.toByteArray()
    }

    fun audioRequest(chunk: ByteArray): ByteArray {
        require(chunk.size <= 4 * 1024 * 1024)
        require(chunk.size <= 2 * 16_000 * 2)
        val request = ByteArrayOutputStream()
        writeBytes(request, 2, chunk)
        return request.toByteArray()
    }

    fun parseResponse(bytes: ByteArray): SaluteResponse {
        val reader = ProtoReader(bytes)
        var transcription: SaluteTranscription? = null
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> transcription = parseTranscription(reader.readBytes())
                else -> reader.skip(tag and 7)
            }
        }
        return SaluteResponse(transcription)
    }

    private fun parseTranscription(bytes: ByteArray): SaluteTranscription {
        val reader = ProtoReader(bytes)
        var eou = false
        var text = ""
        var normalized = ""
        var processedEndMs = 0L
        var startMs = 0L
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                2 -> {
                    val hypothesis = parseHypothesis(reader.readBytes())
                    if (text.isEmpty()) {
                        text = hypothesis.first
                        normalized = hypothesis.second
                        startMs = hypothesis.third
                    }
                }
                3 -> eou = reader.readVarint() != 0L
                5 -> reader.skip(tag and 7)
                6 -> processedEndMs = parseDurationMs(reader.readBytes())
                else -> reader.skip(tag and 7)
            }
        }
        val shown = normalized.ifBlank { text }
        return SaluteTranscription(shown, eou, startMs, processedEndMs)
    }

    private fun parseHypothesis(bytes: ByteArray): Triple<String, String, Long> {
        val reader = ProtoReader(bytes)
        var text = ""
        var normalized = ""
        var startMs = 0L
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> text = reader.readBytes().toString(Charsets.UTF_8)
                2 -> normalized = reader.readBytes().toString(Charsets.UTF_8)
                3 -> startMs = parseDurationMs(reader.readBytes())
                else -> reader.skip(tag and 7)
            }
        }
        return Triple(text, normalized, startMs)
    }

    private fun parseDurationMs(bytes: ByteArray): Long {
        val reader = ProtoReader(bytes)
        var seconds = 0L
        var nanos = 0L
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag ushr 3) {
                1 -> seconds = reader.readVarint()
                2 -> nanos = reader.readVarint()
                else -> reader.skip(tag and 7)
            }
        }
        return seconds * 1_000L + nanos / 1_000_000L
    }

    private fun optionalBool(value: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarintField(out, 1, if (value) 1 else 0)
        return out.toByteArray()
    }

    private fun durationSeconds(seconds: Int): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarintField(out, 1, seconds)
        return out.toByteArray()
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Int) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value.toLong() and 0xffffffffL)
    }

    private fun writeString(out: ByteArrayOutputStream, field: Int, value: String) {
        writeBytes(out, field, value.toByteArray(Charsets.UTF_8))
    }

    private fun writeMessage(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        writeBytes(out, field, value)
    }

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

data class SaluteResponse(val transcription: SaluteTranscription?)

data class SaluteTranscription(
    val text: String,
    val eou: Boolean,
    val startMs: Long,
    val processedEndMs: Long,
)

private class ProtoReader(private val bytes: ByteArray) {
    private var index = 0

    fun hasMore(): Boolean = index < bytes.size

    fun readTag(): Int = readVarint().toInt()

    fun readVarint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            if (index >= bytes.size) error("proto")
            val next = bytes[index++].toInt() and 0xff
            result = result or ((next and 0x7f).toLong() shl shift)
            if (next and 0x80 == 0) return result
            shift += 7
        }
    }

    fun readBytes(): ByteArray {
        val size = readVarint().toInt()
        val end = index + size
        val slice = bytes.copyOfRange(index, end)
        index = end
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
