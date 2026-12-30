package ru.therapycopilot.app.hearing

import android.content.Context
import android.os.SystemClock
import ru.therapycopilot.audio.SoundCheckBuffer
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.speech.AudioRing
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment
import ru.therapycopilot.speech.Recognized
import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.SpeechCutter
import ru.therapycopilot.speech.SpeechPiece
import ru.therapycopilot.speech.SpeechRecognizer
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** The only entry point from sound to text in Lab. */
object SpeechModule {
    fun recognizer(context: Context, engine: SherpaEngine): SpeechRecognizer {
        val cloud = CloudSpeechRuntime.get(context)
        return SpeechRecognizer(
            local = engine::transcribe,
            cloud = cloud::transcribe,
            unsafe = SafetyDetector::matches,
            unavailable = {
                when {
                    cloud.safetyLocked() -> SpeechRecognizer.SAFETY
                    !cloud.hasKey() -> "Нет ключа GigaChat."
                    else -> null
                }
            },
        )
    }

    /** Cuts a finished recording the same way live capture does. */
    fun cut(engine: SherpaEngine, buffer: SoundCheckBuffer, bySpeaker: Boolean): List<SpeechPiece> {
        val ring = AudioRing(buffer.size + 1)
        val pieces = ArrayList<SpeechPiece>()
        val cutter = SpeechCutter(ring, { if (bySpeaker) engine.embedding(it) else null }) { pieces += it }
        var offset = 0
        while (offset < buffer.size) {
            val count = minOf(512, buffer.size - offset)
            val chunk = FloatArray(count) { buffer.samples[offset + it] / 32768f }
            ring.append(chunk)
            engine.vad.acceptWaveform(chunk)
            drain(engine, ring, cutter, bySpeaker)
            cutter.tick(engine.vad.isSpeechDetected())
            chunk.fill(0f)
            offset += count
        }
        engine.vad.flush()
        drain(engine, ring, cutter, bySpeaker)
        cutter.flush()
        ring.clear()
        return pieces
    }

    /** Moves finished segments to the cutter and returns their length in samples. */
    fun drain(engine: SherpaEngine, ring: AudioRing, cutter: SpeechCutter, bySpeaker: Boolean): Int {
        var total = 0
        while (!engine.vad.empty()) {
            val segment = engine.vad.front()
            engine.vad.pop()
            val samples = segment.samples
            total += samples.size
            val quiet = (ring.end - segment.start - samples.size).coerceAtLeast(0)
            val now = SystemClock.elapsedRealtime() - quiet * 1000L / 16_000
            val parts = if (bySpeaker) engine.splitSpeakerTurns(samples) else listOf(samples)
            var at = segment.start
            for (part in parts) {
                val end = at + part.size
                cutter.add(at, end, now - (segment.start + samples.size - end) * 1000L / 16_000)
                part.fill(0f)
                at = end
            }
            samples.fill(0f)
        }
        return total
    }

    fun note(delayMs: Long, tokens: Int?, fallback: String): String {
        val delay = "%.1f с".format(delayMs / 1000.0)
        return if (fallback.isNotEmpty()) "$delay · распознано на телефоне. $fallback"
        else delay + (tokens?.let { " · $it ток." } ?: "")
    }
}

/** Live Lab capture: cuts on the capture thread and recognizes in order on its own thread. */
class LiveSpeech(
    context: Context,
    private val engine: SherpaEngine,
    private val mode: CaptureMode,
    keepContext: Boolean,
) {
    private val recognizer = SpeechModule.recognizer(context, engine)
    private val cloud = CloudSpeechRuntime.get(context)
    private val ring = AudioRing()
    private val queue = LinkedBlockingQueue<SpeechPiece>()
    private val bySpeaker = mode != CaptureMode.ENROLL
    private val cutter = SpeechCutter(ring, { if (bySpeaker) engine.embedding(it) else null }) { piece ->
        HearingRuntime.update { it.copy(pendingSpeech = it.pendingSpeech + 1) }
        queue.put(piece)
    }
    private val end = SpeechPiece(FloatArray(0), 0, 0, null)
    val enroll = ArrayList<FloatArray>()
    val enrollAudio = ArrayList<Float>()
    var speechSamples = 0
        private set

    @Volatile
    private var stopping = false

    private val worker: Thread

    init {
        recognizer.safetyLocked = keepContext && HearingRuntime.speechSafetyLocked
        HearingRuntime.speechSafetyLocked = recognizer.safetyLocked
        worker = thread(name = "hearing-decode") { run() }
    }

    fun accept(chunk: FloatArray) {
        ring.append(chunk)
        engine.vad.acceptWaveform(chunk)
        drain()
        cutter.tick(engine.vad.isSpeechDetected())
        markHeld()
    }

    fun pause() {
        cutter.flush()
        markHeld()
    }

    private fun drain() {
        speechSamples += SpeechModule.drain(engine, ring, cutter, bySpeaker)
    }

    private fun markHeld() {
        if (HearingRuntime.snapshot().heldSpeech != cutter.holding) {
            HearingRuntime.update { it.copy(heldSpeech = cutter.holding) }
        }
    }

    /** Stopping must not block the main thread, so leftovers go to GigaAM. */
    fun finish() {
        stopping = true
        engine.vad.flush()
        drain()
        cutter.flush()
        markHeld()
        ring.clear()
        queue.put(end)
        worker.join()
    }

    private fun run() {
        var nextId = (HearingRuntime.snapshot().utterances.maxOfOrNull { it.id } ?: 0) + 1
        while (true) {
            val piece = queue.take()
            if (piece === end) return
            try {
                val result = if (stopping) {
                    Recognized(recognizer.recognizeOnPhone(piece.samples), SpeechRecognizer.STOPPED)
                } else {
                    recognizer.recognize(piece.samples) { stopping }
                }
                HearingRuntime.speechSafetyLocked = recognizer.safetyLocked
                publish(nextId++, piece, result)
            } catch (_: Exception) {
                HearingRuntime.update { it.copy(error = "Не удалось распознать реплику.") }
            } finally {
                piece.samples.fill(0f)
                HearingRuntime.update { it.copy(pendingSpeech = (it.pendingSpeech - 1).coerceAtLeast(0)) }
            }
        }
    }

    private fun publish(id: Int, piece: SpeechPiece, result: Recognized) {
        val samples = piece.samples
        val duration = piece.speechSamples / 16_000f
        val latency = SystemClock.elapsedRealtime() - piece.endedAt
        val embedding = engine.embedding(samples)
        if (mode == CaptureMode.ENROLL) {
            if (embedding != null) enroll += embedding
            val take = minOf((30 * 16_000 - enrollAudio.size).coerceAtLeast(0), samples.size)
            for (i in 0 until take) enrollAudio += samples[i]
        }
        val print = HearingRuntime.voicePrint
        val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
        val role = if (mode == CaptureMode.ENROLL) HeardRole.SPECIALIST
        else RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds)
        val utterance = LiveUtterance(id, role, result.text.ifBlank { "…" }, duration, latency, similarity, result.fallback, result.tokens)
        ru.therapycopilot.app.meeting.MeetingTally.record(utterance)
        val warning = cloud.warning()
        HearingRuntime.update { current ->
            current.copy(
                utterances = (current.utterances + utterance).takeLast(12),
                segments = current.segments + HeardSegment(role, result.text, duration, latency, similarity),
                status = "Идёт запись. Последняя реплика готова за $latency мс. $warning".trim(),
            )
        }
    }
}
