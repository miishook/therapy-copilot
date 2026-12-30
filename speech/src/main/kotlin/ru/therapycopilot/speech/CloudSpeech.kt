package ru.therapycopilot.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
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

/** Text from the phone recognizer. [fallback] stays empty: sound is not sent away. */
data class Recognized(val text: String, val fallback: String = "", val tokens: Int? = null) {
    val onPhone: Boolean get() = true
}

/**
 * The single recognizer. Calls are blocking and sequential, so order is kept.
 * Every piece is recognized on the phone. Sound is not uploaded.
 */
class SpeechRecognizer(
    private val provider: RecognitionProvider,
    private val unsafe: (String) -> Boolean = { false },
) {
    @Volatile
    var safetyLocked = false

    fun recognize(samples: FloatArray, cancelled: () -> Boolean = { false }): Recognized {
        if (cancelled()) return Recognized("")
        val text = provider.transcribe(samples)
        if (unsafe(text)) safetyLocked = true
        return Recognized(text)
    }

    /** Same phone recognition, for the quality test. */
    fun recognizeOnPhone(samples: FloatArray): String = provider.transcribe(samples)
}
