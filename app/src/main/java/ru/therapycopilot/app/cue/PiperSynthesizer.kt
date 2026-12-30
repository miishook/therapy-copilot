package ru.therapycopilot.app.cue

import android.content.Context
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import ru.therapycopilot.speech.PcmAudio
import ru.therapycopilot.speech.SpeechSynthesizer
import ru.therapycopilot.speech.TtsPack
import java.io.File

class PiperSynthesizer(
    context: Context,
    modelRoot: File,
) : SpeechSynthesizer {
    private val tts = OfflineTts(
        assetManager = null,
        config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(modelRoot, TtsPack.MODEL).absolutePath,
                    tokens = File(modelRoot, TtsPack.TOKENS).absolutePath,
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
        ),
    )

    init {
        val ready = piperPhonemizeInitialize(context.applicationContext)
        if (ready < 0) {
            tts.release()
            throw IllegalStateException("Не удалось подготовить русское произношение.")
        }
    }

    override fun synthesize(text: String, speed: Float): PcmAudio {
        val voice = tts.lang().ifBlank { "ru" }
        val phonemes = piperPhonemizeText(text, voice)
            ?: throw IllegalStateException("Не удалось разобрать фразу для голоса.")
        return try {
            val sentences = Array(phonemes.numSentences) { index -> phonemes.getPhonemes(index) }
                .filter { it.isNotEmpty() }
                .toTypedArray()
            if (sentences.isEmpty()) {
                throw IllegalStateException("Фраза не дала звука.")
            }
            val audio = tts.generateWithConfig(
                "",
                GenerationConfig(
                    sid = 0,
                    speed = speed.coerceIn(0.7f, 1.4f),
                    phonemeCodepoints = sentences,
                ),
            )
            if (audio.samples.isEmpty() || audio.sampleRate <= 0) {
                throw IllegalStateException("Голос не собрал звук.")
            }
            PcmAudio(audio.samples, audio.sampleRate)
        } finally {
            phonemes.close()
        }
    }

    override fun release() {
        tts.release()
    }
}
