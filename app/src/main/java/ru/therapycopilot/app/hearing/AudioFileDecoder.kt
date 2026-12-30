package ru.therapycopilot.app.hearing

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.roundToInt

class AudioDecodeError(message: String) : Exception(message)

/** Decodes a picked audio file to 16 kHz mono float samples. Nothing is written to disk. */
object AudioFileDecoder {
    const val MAX_SECONDS = 15 * 60
    private const val TARGET_RATE = 16_000

    fun decode(context: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw AudioDecodeError("В файле нет звуковой дорожки.")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw AudioDecodeError("Не удалось прочитать формат файла.")
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) inputFormat.getLong(MediaFormat.KEY_DURATION) else -1L
            if (durationUs > MAX_SECONDS * 1_000_000L) throw AudioDecodeError("Файл длиннее 15 минут. Для проверки нужна запись до 15 минут.")
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(inputFormat, null, null, 0)
                codec.start()
                return decodeLoop(extractor, codec)
            } finally {
                codec.stop()
                codec.release()
            }
        } catch (error: AudioDecodeError) {
            throw error
        } catch (_: Exception) {
            throw AudioDecodeError("Не удалось прочитать аудиофайл.")
        } finally {
            extractor.release()
        }
    }

    private fun decodeLoop(extractor: MediaExtractor, codec: MediaCodec): FloatArray {
        val pcm = ArrayList<Short>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var sampleRate = 16_000
        var channels = 1
        while (!outputDone) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index) ?: throw AudioDecodeError("Не удалось прочитать аудиофайл.")
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                else -> if (index >= 0) {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val shorts = ShortArray(info.size / 2)
                        buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().get(shorts)
                        var frame = 0
                        while (frame + channels <= shorts.size) {
                            var sum = 0
                            for (channel in 0 until channels) sum += shorts[frame + channel]
                            pcm += (sum / channels).toShort()
                            frame += channels
                        }
                        if (pcm.size > MAX_SECONDS * sampleRate) {
                            codec.releaseOutputBuffer(index, false)
                            throw AudioDecodeError("Файл длиннее 15 минут. Для проверки нужна запись до 15 минут.")
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
        if (pcm.isEmpty()) throw AudioDecodeError("В файле не нашлось звука.")
        val mono = FloatArray(pcm.size) { pcm[it] / 32768f }
        return if (sampleRate == TARGET_RATE) mono else resample(mono, sampleRate, TARGET_RATE)
    }

    internal fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (input.isEmpty() || fromRate <= 0) return FloatArray(0)
        val outSize = (input.size.toLong() * toRate / fromRate).toInt().coerceAtLeast(1)
        return FloatArray(outSize) { index ->
            val source = index.toDouble() * fromRate / toRate
            val left = source.toInt().coerceIn(0, input.lastIndex)
            val right = (left + 1).coerceAtMost(input.lastIndex)
            val frac = (source - left).toFloat()
            input[left] * (1 - frac) + input[right] * frac
        }
    }
}
