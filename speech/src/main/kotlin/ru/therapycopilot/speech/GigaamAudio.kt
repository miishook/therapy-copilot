package ru.therapycopilot.speech

import java.io.InputStream
import kotlin.math.abs
import kotlin.math.sqrt

data class WavFormat(
    val channels: Int,
    val sampleRate: Int,
    val bits: Int,
    val dataBytes: Long,
)

/** Streams PCM WAV into 16 kHz mono float samples without holding the whole file. */
class WavPcmReader(private val input: InputStream) {
    val format: WavFormat
    private var dataLeft: Long
    private var sourceFrames = 0L
    private var emitted = 0L
    private var previous = 0f
    private var havePrevious = false
    private var pending = FloatArray(0)
    private var pendingAt = 0

    init {
        format = readHeader(input)
        dataLeft = format.dataBytes
    }

    fun read16k(maxSamples: Int): FloatArray? {
        val out = ArrayList<Float>(maxSamples)
        while (out.size < maxSamples) {
            val sample = next16k() ?: break
            out += sample
        }
        return if (out.isEmpty()) null else out.toFloatArray()
    }

    fun durationSeconds(): Double = if (format.sampleRate == 0) 0.0 else (format.dataBytes / (format.channels * (format.bits / 8)).coerceAtLeast(1)).toDouble() / format.sampleRate

    private fun next16k(): Float? {
        if (format.sampleRate == 16_000) return nextSource()
        val step = format.sampleRate.toDouble() / 16_000.0
        val position = emitted * step
        val index = position.toInt()
        while (sourceFrames <= index + 1) {
            val sample = nextSource() ?: return null
            if (!havePrevious) {
                previous = sample
                havePrevious = true
            } else {
                pendingAppend(sample)
            }
        }
        val frac = (position - index).toFloat()
        val left = sampleAt(index)
        val right = sampleAt(index + 1)
        emitted += 1
        return left * (1 - frac) + right * frac
    }

    private fun sampleAt(index: Int): Float {
        if (index <= 0) return previous
        val at = pendingAt + index - 1
        return if (at < pending.size) pending[at] else pending.lastOrNull() ?: previous
    }

    private fun pendingAppend(sample: Float) {
        if (pendingAt > 0 && pendingAt > 4_096) {
            pending = pending.copyOfRange(pendingAt, pending.size)
            pendingAt = 0
        }
        pending += sample
    }

    private fun nextSource(): Float? {
        val frameBytes = format.channels * (format.bits / 8)
        if (dataLeft < frameBytes) return null
        val frame = ByteArray(frameBytes)
        var read = 0
        while (read < frameBytes) {
            val count = input.read(frame, read, frameBytes - read)
            if (count < 0) return null
            read += count
        }
        dataLeft -= frameBytes
        sourceFrames += 1
        var sum = 0f
        for (channel in 0 until format.channels) sum += sample(frame, channel)
        return sum / format.channels
    }

    private fun sample(frame: ByteArray, channel: Int): Float {
        val width = format.bits / 8
        val at = channel * width
        return when (format.bits) {
            16 -> {
                val value = (frame[at].toInt() and 0xff) or (frame[at + 1].toInt() shl 8)
                (if (value > 32767) value - 65536 else value) / 32768f
            }
            24 -> {
                var value = (frame[at].toInt() and 0xff) or ((frame[at + 1].toInt() and 0xff) shl 8) or (frame[at + 2].toInt() shl 16)
                if (value and 0x800000 != 0) value -= 0x1000000
                value / 8388608f
            }
            32 -> {
                val value = (frame[at].toInt() and 0xff) or ((frame[at + 1].toInt() and 0xff) shl 8) or
                    ((frame[at + 2].toInt() and 0xff) shl 16) or (frame[at + 3].toInt() shl 24)
                value / 2147483648f
            }
            else -> 0f
        }
    }

    companion object {
        fun readHeader(input: InputStream): WavFormat {
            val header = ByteArray(12)
            readFully(input, header)
            require(header.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF") { "not wav" }
            require(header.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WAVE") { "not wav" }
            var channels = 0
            var rate = 0
            var bits = 0
            var data = 0L
            while (true) {
                val chunk = ByteArray(8)
                readFully(input, chunk)
                val id = chunk.copyOfRange(0, 4).toString(Charsets.US_ASCII)
                val size = le32(chunk, 4).toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val fmt = ByteArray(size.toInt())
                    readFully(input, fmt)
                    require(le16(fmt, 0) == 1) { "not pcm" }
                    channels = le16(fmt, 2)
                    rate = le32(fmt, 4)
                    bits = le16(fmt, 14)
                } else if (id == "data") {
                    data = size
                    break
                } else {
                    skip(input, size)
                }
                if (size % 2 == 1L) skip(input, 1)
            }
            require(channels in 1..2 && rate > 0 && bits in setOf(16, 24, 32) && data > 0) { "unsupported wav" }
            return WavFormat(channels, rate, bits, data)
        }

        private fun readFully(input: InputStream, target: ByteArray) {
            var read = 0
            while (read < target.size) {
                val count = input.read(target, read, target.size - read)
                require(count >= 0) { "short wav" }
                read += count
            }
        }

        private fun skip(input: InputStream, count: Long) {
            var left = count
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped <= 0) {
                    if (input.read() < 0) return
                    left -= 1
                } else left -= skipped
            }
        }

        private fun le16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
        private fun le32(bytes: ByteArray, at: Int) =
            (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
                ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)
    }
}

data class SpeechChunk(val startSample: Long, val samples: FloatArray)

/** Cuts near 9-20 seconds at the quietest point. Adjacent chunks do not overlap or skip samples. */
class SpeechChunker(
    private val minSamples: Int = 9 * 16_000,
    private val maxSamples: Int = 20 * 16_000,
) {
    private var buffer = FloatArray(0)
    private var origin = 0L

    fun accept(samples: FloatArray): List<SpeechChunk> {
        buffer += samples
        val chunks = ArrayList<SpeechChunk>()
        while (buffer.size >= maxSamples) chunks += cut()
        return chunks
    }

    fun finish(): SpeechChunk? {
        if (buffer.isEmpty()) return null
        val chunk = SpeechChunk(origin, buffer)
        origin += buffer.size
        buffer = FloatArray(0)
        return chunk
    }

    private fun cut(): SpeechChunk {
        val window = 4_800
        var best = minSamples
        var bestScore = Float.MAX_VALUE
        var at = minSamples
        while (at + window <= buffer.size && at <= maxSamples) {
            var energy = 0.0
            for (i in at until at + window) energy += buffer[i] * buffer[i]
            val score = sqrt(energy / window).toFloat()
            if (score < bestScore) {
                bestScore = score
                best = at + window / 2
            }
            at += 800
        }
        val cutAt = best.coerceIn(minSamples, buffer.size)
        val chunk = SpeechChunk(origin, buffer.copyOfRange(0, cutAt))
        buffer = buffer.copyOfRange(cutAt, buffer.size)
        origin += cutAt
        return chunk
    }
}

fun rms(samples: FloatArray): Float {
    if (samples.isEmpty()) return 0f
    var sum = 0.0
    for (value in samples) sum += value * value
    return sqrt(sum / samples.size).toFloat()
}

@Suppress("unused")
private fun keepAbs() = abs(0f)
