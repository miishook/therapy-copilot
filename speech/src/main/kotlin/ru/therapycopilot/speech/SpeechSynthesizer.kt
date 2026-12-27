package ru.therapycopilot.speech

data class PcmAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)

interface SpeechSynthesizer {
    fun synthesize(text: String, speed: Float): PcmAudio
    fun release()
}
