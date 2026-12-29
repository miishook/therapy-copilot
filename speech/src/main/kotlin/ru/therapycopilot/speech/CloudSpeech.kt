package ru.therapycopilot.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

enum class RecognitionMode(val titleRu: String) {
    PHONE("на телефоне"),
    GIGACHAT("GigaChat"),
    DEEPSEEK("DeepSeek"),
}

object Wav {
    const val SAMPLE_RATE = 16_000

    /** 16 kHz mono 16-bit PCM WAV, built in memory. */
    fun encode(samples: FloatArray): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        out.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        out.put("data".toByteArray()).putInt(dataBytes)
        for (sample in samples) out.putShort((sample * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
        return out.array()
    }
}

object CloudPieces {
    const val MIN_SAMPLES = 2 * Wav.SAMPLE_RATE
    const val MAX_SAMPLES = 25 * Wav.SAMPLE_RATE
    private const val SILENCE_PEAK = 0.001f

    fun silent(samples: FloatArray): Boolean = samples.none { abs(it) >= SILENCE_PEAK }

    fun sendable(samples: FloatArray): Boolean = samples.size >= MIN_SAMPLES && !silent(samples)

    /** Splits a piece longer than 25 seconds into equal parts. */
    fun split(samples: FloatArray): List<FloatArray> {
        if (samples.size <= MAX_SAMPLES) return listOf(samples)
        val parts = (samples.size + MAX_SAMPLES - 1) / MAX_SAMPLES
        return (0 until parts).map { i ->
            samples.copyOfRange((samples.size.toLong() * i / parts).toInt(), (samples.size.toLong() * (i + 1) / parts).toInt())
        }
    }

    fun send(samples: FloatArray, cloud: (ByteArray) -> String): String {
        val texts = split(samples).map { part ->
            val wav = Wav.encode(part)
            try {
                cloud(wav).trim()
            } finally {
                wav.fill(0)
                if (part !== samples) part.fill(0f)
            }
        }
        return texts.filter { it.isNotEmpty() }.joinToString(" ")
    }
}

/** Thrown with a message that is safe to show: no audio, text, keys or response bodies. */
class CloudSpeechException(message: String, val cooldown: Boolean = true) : Exception(message)

class CloudSpeechCancelled : Exception()

data class Recognized(val text: String, val note: String = "")

/** Picks cloud or on-device text for one live speech piece. */
class CloudSpeechRouter(
    private val now: () -> Long,
    private val unsafe: (String) -> Boolean,
) {
    private var retryAt = 0L
    private var lastFailure = ""
    private var lastMode = RecognitionMode.PHONE

    var safetyLocked = false

    fun recognize(
        mode: RecognitionMode,
        samples: FloatArray,
        local: () -> String,
        cloud: (ByteArray) -> String,
    ): Recognized {
        if (mode != lastMode) {
            lastMode = mode
            retryAt = 0L
        }
        val onPhone = local()
        if (mode == RecognitionMode.PHONE) return Recognized(onPhone)
        if (unsafe(onPhone)) safetyLocked = true
        if (safetyLocked) return Recognized(onPhone, SAFETY_NOTE)
        if (!CloudPieces.sendable(samples)) return Recognized(onPhone, lastFailure.takeIf { now() < retryAt }.orEmpty())
        if (now() < retryAt) return Recognized(onPhone, lastFailure)
        return try {
            val text = CloudPieces.send(samples, cloud)
            if (unsafe(text)) safetyLocked = true
            Recognized(text, if (safetyLocked) SAFETY_NOTE else "")
        } catch (_: CloudSpeechCancelled) {
            Recognized(onPhone)
        } catch (error: Exception) {
            val reason = (error as? CloudSpeechException)?.message ?: "Запрос к ${mode.titleRu} не выполнен."
            lastFailure = "$reason Распознаёт телефон."
            if ((error as? CloudSpeechException)?.cooldown != false) retryAt = now() + COOLDOWN_MS
            Recognized(onPhone, lastFailure)
        }
    }

    companion object {
        const val COOLDOWN_MS = 15_000L
        const val SAFETY_NOTE = "Сигнал безопасности: звук больше не отправляется. Распознаёт телефон."
        const val LAG_NOTE = "Распознавание отстаёт"

        fun lagging(waiting: Int): Boolean = waiting >= 1
    }
}
