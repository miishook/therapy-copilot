package ru.therapycopilot.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.roundToInt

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

/** Thrown with a message that is safe to show: no audio, text, keys or response bodies. */
class CloudSpeechException(message: String) : Exception(message)

class CloudSpeechCancelled : Exception()

data class CloudText(val text: String, val tokens: Int?)

/** [fallback] is empty when GigaChat answered, otherwise it says why the phone did. */
data class Recognized(val text: String, val fallback: String = "", val tokens: Int? = null) {
    val onPhone: Boolean get() = fallback.isNotEmpty()
}

/**
 * The single recognizer for Lab. Calls are blocking and sequential, so order is kept.
 * GigaAM runs alongside the GigaChat request and supplies the text when GigaChat fails.
 */
class SpeechRecognizer(
    private val local: (FloatArray) -> String,
    private val cloud: (wav: ByteArray, abandoned: () -> Boolean) -> CloudText,
    private val unsafe: (String) -> Boolean,
    private val unavailable: () -> String? = { null },
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    @Volatile
    var safetyLocked = false

    fun recognize(samples: FloatArray, cancelled: () -> Boolean = { false }): Recognized {
        val blocked = if (safetyLocked) SAFETY else unavailable()
        if (blocked != null) return fallback(local(samples), blocked)

        val padded = if (samples.size < SpeechCutter.MIN) samples.copyOf(SpeechCutter.MIN) else samples
        val wav = Wav.encode(padded)
        if (padded !== samples) padded.fill(0f)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
        val task = FutureTask {
            try {
                cloud(wav) { abandoned.get() }
            } finally {
                wav.fill(0)
            }
        }
        Thread(task, "speech-gigachat").apply { isDaemon = true }.start()
        try {
            val onPhone = local(samples)
            if (unsafe(onPhone)) {
                safetyLocked = true
                return Recognized(onPhone, SAFETY)
            }
            while (true) {
                if (cancelled()) return Recognized(onPhone, STOPPED)
                val left = (deadline - System.nanoTime()) / 1_000_000
                try {
                    val answer = task.get(left.coerceIn(0, 50), TimeUnit.MILLISECONDS)
                    if (unsafe(answer.text)) safetyLocked = true
                    return Recognized(answer.text.trim(), tokens = answer.tokens)
                } catch (_: TimeoutException) {
                    if (left <= 0) return Recognized(onPhone, TIMEOUT)
                } catch (error: ExecutionException) {
                    val reason = (error.cause as? CloudSpeechException)?.message ?: "Запрос к GigaChat не выполнен."
                    return Recognized(onPhone, reason)
                }
            }
        } finally {
            abandoned.set(true)
        }
    }

    /** GigaAM alone, for the quality test. */
    fun recognizeOnPhone(samples: FloatArray): String = local(samples)

    private fun fallback(text: String, reason: String): Recognized {
        if (unsafe(text)) safetyLocked = true
        return Recognized(text, reason)
    }

    companion object {
        const val TIMEOUT_MS = 10_000L
        const val SAFETY = "Сигнал безопасности, звук не отправляется."
        const val TIMEOUT = "GigaChat не ответил за 10 секунд."
        const val STOPPED = "Запись остановлена."
    }
}
