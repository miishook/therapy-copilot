package ru.therapycopilot.app.hearing

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.SpeakerTurnSplit
import ru.therapycopilot.speech.SpeakerWindowScore

class SherpaEngine(modelRoot: File) {
    private val recognizer = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 64, dither = 0f),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(modelRoot, "encoder.int8.onnx").absolutePath,
                    decoder = File(modelRoot, "decoder.onnx").absolutePath,
                    joiner = File(modelRoot, "joiner.onnx").absolutePath,
                ),
                tokens = File(modelRoot, "tokens.txt").absolutePath,
                modelType = "nemo_transducer",
                numThreads = 4,
                provider = "cpu",
            ),
        ),
    )

    val vad = Vad(
        assetManager = null,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = File(modelRoot, "silero_vad.onnx").absolutePath,
                threshold = 0.5f,
                minSilenceDuration = 0.22f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 25f,
            ),
            sampleRate = 16_000,
            numThreads = 1,
            provider = "cpu",
        ),
    )

    private val speaker = SpeakerEmbeddingExtractor(
        assetManager = null,
        config = SpeakerEmbeddingExtractorConfig(
            model = File(modelRoot, "speaker.onnx").absolutePath,
            numThreads = 2,
            debug = false,
            provider = "cpu",
        ),
    )

    fun transcribe(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun splitSpeakerTurns(samples: FloatArray): List<FloatArray> {
        val pieces = ArrayList<FloatArray>()
        var rest = samples
        while (true) {
            val cut = speakerCut(rest) ?: break
            pieces += rest.copyOfRange(0, cut)
            rest = rest.copyOfRange(cut, rest.size)
        }
        pieces += rest
        return pieces
    }

    fun speakerCut(samples: FloatArray): Int? {
        if (samples.size < SpeakerTurnSplit.MIN_PIECE_SAMPLES * 2) return null
        val anchor = embedding(samples.copyOfRange(0, SpeakerTurnSplit.WINDOW_SAMPLES)) ?: return null
        val tailStart = samples.size - SpeakerTurnSplit.TAIL_SAMPLES
        val tail = embedding(samples.copyOfRange(tailStart, samples.size)) ?: return null
        if (RoleClassifier.cosine(anchor, tail) >= SpeakerTurnSplit.CHANGE_BELOW) return null
        val windows = SpeakerTurnSplit.windowStarts(samples.size).mapNotNull { start ->
            val piece = samples.copyOfRange(start, start + SpeakerTurnSplit.WINDOW_SAMPLES)
            val embedding = embedding(piece) ?: return@mapNotNull null
            SpeakerWindowScore(start, RoleClassifier.cosine(anchor, embedding))
        }
        return SpeakerTurnSplit.cutAfterAnchor(samples.size, windows)
    }

    fun embedding(samples: FloatArray): FloatArray? {
        if (samples.size < 16_000) return null
        val stream = speaker.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            stream.inputFinished()
            if (!speaker.isReady(stream)) null else speaker.compute(stream)
        } finally {
            stream.release()
        }
    }

    fun release() {
        vad.release()
        recognizer.release()
        speaker.release()
    }
}
