package ru.therapycopilot.app.cue

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import ru.therapycopilot.speech.PcmAudio
import ru.therapycopilot.speech.SpeechSynthesizer
import ru.therapycopilot.speech.TtsPack
import java.io.File

class PiperSynthesizer(modelRoot: File) : SpeechSynthesizer {
    private val tts = OfflineTts(
        assetManager = null,
        config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(modelRoot, TtsPack.MODEL).absolutePath,
                    tokens = File(modelRoot, TtsPack.TOKENS).absolutePath,
                    dataDir = File(modelRoot, TtsPack.ESPEAK_DIR).absolutePath,
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
        ),
    )

    override fun synthesize(text: String, speed: Float): PcmAudio {
        val audio = tts.generate(text, 0, speed.coerceIn(0.7f, 1.4f))
        return PcmAudio(audio.samples, audio.sampleRate)
    }

    override fun release() {
        tts.release()
    }
}
