package ru.therapycopilot.speech

import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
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
    private var emitted = 0L
    private val ring = FloatArray(512)
    private var ringStart = 0L
    private var written = 0L
    private var ended = false

    init {
        format = readHeader(input)
        dataLeft = format.dataBytes
    }

    fun read16k(maxSamples: Int): FloatArray? {
        val out = FloatArray(maxSamples)
        var count = 0
        while (count < maxSamples) {
            val sample = next16k() ?: break
            out[count] = sample
            count += 1
        }
        return when (count) {
            0 -> null
            maxSamples -> out
            else -> out.copyOf(count)
        }
    }

    fun durationSeconds(): Double = if (format.sampleRate == 0) 0.0 else (format.dataBytes / (format.channels * (format.bits / 8)).coerceAtLeast(1)).toDouble() / format.sampleRate

    private fun next16k(): Float? {
        if (format.sampleRate == 16_000) return nextSource()
        val step = format.sampleRate.toDouble() / 16_000.0
        val position = emitted * step
        val need = floor(position).toLong() + RADIUS
        while (!ended && written <= need) {
            val sample = nextSource()
            if (sample == null) ended = true else push(sample)
        }
        if (written == 0L) return null
        if (position >= written) return null
        val sample = interpolate(position)
        emitted += 1
        dropBefore(floor(position).toLong() - RADIUS)
        return sample
    }

    private fun interpolate(position: Double): Float {
        val cutoff = if (format.sampleRate > 16_000) {
            0.45 * 16_000.0 / format.sampleRate
        } else {
            0.45
        }
        var sum = 0.0
        var weightSum = 0.0
        val center = floor(position).toInt()
        for (index in (center - RADIUS + 1)..(center + RADIUS)) {
            val distance = position - index
            if (abs(distance) >= RADIUS) continue
            val window = 0.5 * (1.0 + cos(PI * distance / RADIUS))
            val weight = window * sinc(2.0 * cutoff * distance)
            sum += sourceAt(index.toLong()) * weight
            weightSum += weight
        }
        return if (weightSum == 0.0) sourceAt(center.toLong()) else (sum / weightSum).toFloat()
    }

    private fun push(sample: Float) {
        if (written - ringStart >= ring.size) dropBefore(written - ring.size + 1)
        ring[(written % ring.size).toInt()] = sample
        written += 1
    }

    private fun sourceAt(index: Long): Float {
        if (written == 0L) return 0f
        val clamped = index.coerceIn(0L, written - 1).coerceAtLeast(ringStart)
        return ring[(clamped % ring.size).toInt()]
    }

    private fun dropBefore(index: Long) {
        if (index > ringStart) ringStart = min(index, written)
    }

    private fun sinc(value: Double): Double {
        if (abs(value) < 1e-8) return 1.0
        val angle = PI * value
        return sin(angle) / angle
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

        private const val RADIUS = 24
    }
}

data class SpeechChunk(val startSample: Long, val samples: FloatArray)

/** Cuts near 9-20 seconds at the quietest point. Adjacent chunks do not overlap or skip samples. */
class SpeechChunker(
    private val minSamples: Int = 9 * 16_000,
    private val maxSamples: Int = 20 * 16_000,
) {
    private var buffer = FloatArray(maxSamples + 16_000)
    private var filled = 0
    private var origin = 0L

    fun accept(samples: FloatArray): List<SpeechChunk> {
        val chunks = ArrayList<SpeechChunk>()
        var offset = 0
        while (offset < samples.size) {
            val room = buffer.size - filled
            val take = min(room, samples.size - offset)
            samples.copyInto(buffer, filled, offset, offset + take)
            filled += take
            offset += take
            while (filled >= maxSamples) chunks += cut()
        }
        return chunks
    }

    fun finish(): SpeechChunk? {
        if (filled == 0) return null
        val chunk = SpeechChunk(origin, buffer.copyOf(filled))
        origin += filled
        filled = 0
        return chunk
    }

    private fun cut(): SpeechChunk {
        val window = 4_800
        var best = minSamples
        var bestScore = Float.MAX_VALUE
        var at = minSamples
        while (at + window <= filled && at <= maxSamples) {
            var energy = 0.0
            for (i in at until at + window) energy += buffer[i] * buffer[i]
            val score = sqrt(energy / window).toFloat()
            if (score < bestScore) {
                bestScore = score
                best = at + window / 2
            }
            at += 800
        }
        val cutAt = best.coerceIn(minSamples, filled)
        val chunk = SpeechChunk(origin, buffer.copyOfRange(0, cutAt))
        val remain = filled - cutAt
        if (remain > 0) buffer.copyInto(buffer, 0, cutAt, filled)
        filled = remain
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
