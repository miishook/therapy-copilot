package ru.therapycopilot.app.hearing

import com.k2fsa.sherpa.onnx.SpeechSegment
import ru.therapycopilot.app.BuildConfig
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.speech.CloudRecognizer
import ru.therapycopilot.speech.PhoneRecognizer
import ru.therapycopilot.speech.RecognitionCuts
import ru.therapycopilot.speech.ShortJoiner
import ru.therapycopilot.speech.SpeakerTurnSplit
import ru.therapycopilot.speech.SpeechRecognizer
import ru.therapycopilot.speech.Spoken
import java.util.ArrayDeque

/** Captured audio kept in memory. Positions are absolute sample counts since capture began. */
class AudioHistory(private val keepSamples: Int = 75 * 16_000) {
    private var buffer = FloatArray(0)
    private var base = 0L

    val end: Long @Synchronized get() = base + buffer.size

    @Synchronized
    fun append(chunk: FloatArray) {
        buffer += chunk
        if (buffer.size > keepSamples + 160_000) drop(end - keepSamples)
    }

    @Synchronized
    fun copy(from: Long, to: Long): FloatArray {
        val a = (from - base).coerceIn(0, buffer.size.toLong()).toInt()
        val b = (to - base).coerceIn(a.toLong(), buffer.size.toLong()).toInt()
        return buffer.copyOfRange(a, b)
    }

    @Synchronized
    fun drop(before: Long) {
        val n = (before - base).coerceIn(0, buffer.size.toLong()).toInt()
        if (n <= 0) return
        buffer.fill(0f, 0, n)
        buffer = buffer.copyOfRange(n, buffer.size)
        base += n
    }

    @Synchronized
    fun clear() {
        buffer.fill(0f)
        buffer = FloatArray(0)
    }
}

sealed class SpeechEvent {
    class VadSegment(val segment: SpeechSegment, val endedAt: Long, val alreadyEmitted: Int) : SpeechEvent()
    class SpeakerCheck(val from: Long, val snapshot: FloatArray, val alreadyEmitted: Int) : SpeechEvent()
}

class RecognizedPiece(
    val samples: FloatArray,
    val text: String,
    val endedAt: Long,
    val onPhone: Boolean,
    val reason: String,
    val delayMs: Long,
    val tokens: Int?,
)

/**
 * Turns speech events into text through one [SpeechRecognizer]. Results are published in event
 * order on the pipeline thread. Offline keeps the stage 1 cutting; lab cuts for GigaChat.
 */
class SpeechPipeline(
    private val engine: SherpaEngine,
    mode: CaptureMode,
    private val cloud: CloudSpeech,
    private val publish: (RecognizedPiece) -> Unit,
    private val onSpeakerCut: (Int) -> Unit,
    private val onPending: (Int) -> Unit,
) {
    val history = AudioHistory()
    private val lab = BuildConfig.LAB && mode != CaptureMode.ENROLL
    private val events = ArrayDeque<SpeechEvent>()
    private val lock = Object()
    private var captureDone = false
    private var outstanding = 0

    /** Audio of submitted lab pieces, wiped once every piece is delivered. */
    private val held = ArrayList<FloatArray>()

    /**
     * Speaker checks split audio that the capture thread still appends to. They are held until
     * this much audio after the cut has arrived, so the context after the cut is real.
     */
    private var waitingCheck: SpeechEvent.SpeakerCheck? = null

    private fun heldBack(event: SpeechEvent): Boolean {
        val check = waitingCheck ?: return false
        if (history.end < check.from + check.snapshot.size + RecognitionCuts.PAD) return true
        waitingCheck = null
        speakerCheck(check)
        check.snapshot.fill(0f)
        return false
    }

    private val cloudRecognizer: CloudRecognizer? = if (lab) {
        CloudRecognizer(
            now = { android.os.SystemClock.elapsedRealtime() },
            local = engine::transcribe,
            unsafe = SafetyDetector::matches,
            send = { wav -> cloud.transcribe(wav).let { CloudRecognizer.CloudText(it.first, it.second) } },
        ).also { it.safetyLocked = cloud.safetyLocked() || HearingRuntime.speechSafetyLocked }
    } else {
        null
    }
    private val recognizer: SpeechRecognizer = cloudRecognizer
        ?: PhoneRecognizer({ android.os.SystemClock.elapsedRealtime() }, engine::transcribe)

    private val joiner = ShortJoiner { from, to, endedAt -> emitRange(from, to, endedAt) }
    private val worker = Thread({ run() }, "hearing-decode").apply { start() }

    @Volatile
    var pending = 0
        private set

    fun post(event: SpeechEvent) = synchronized(lock) {
        events.addLast(event)
        recount()
        lock.notifyAll()
    }

    fun finish() {
        synchronized(lock) {
            captureDone = true
            lock.notifyAll()
        }
        worker.join()
        history.clear()
    }

    private fun recount() {
        pending = outstanding + (cloudRecognizer?.pending() ?: 0)
        onPending(pending)
    }

    private fun run() {
        while (true) {
            val event = synchronized(lock) {
                while (events.isEmpty() && !captureDone) lock.wait()
                if (events.isEmpty()) null else events.removeFirst().also { outstanding--; recount() }
            } ?: break
            try {
                if (lab && heldBack(event)) {
                    waitingCheck = event as SpeechEvent.SpeakerCheck
                    synchronized(lock) { outstanding++; recount() }
                    continue
                }
                when (event) {
                    is SpeechEvent.SpeakerCheck -> speakerCheck(event)
                    is SpeechEvent.VadSegment -> segment(event)
                }
            } catch (_: Exception) {
            }
            reportSafety()
        }
        waitingCheck?.let {
            waitingCheck = null
            synchronized(lock) { outstanding--; recount() }
            speakerCheck(it)
            it.snapshot.fill(0f)
        }
        if (lab) joiner.flush()
        recognizer.finish()
        held.forEach { it.fill(0f) }
        held.clear()
        reportSafety()
    }

    private fun reportSafety() {
        cloudRecognizer?.let { HearingRuntime.speechSafetyLocked = it.safetyLocked }
    }

    private fun speakerCheck(event: SpeechEvent.SpeakerCheck) {
        val cut = engine.speakerCut(event.snapshot)
        event.snapshot.fill(0f)
        if (cut == null) return
        onSpeakerCut(cut)
        val from = event.from + event.alreadyEmitted
        val to = event.from + cut
        if (lab) {
            joiner.flush()
            emitRange(from, to, android.os.SystemClock.elapsedRealtime())
        } else {
            submitPhone(history.copy(from, to), android.os.SystemClock.elapsedRealtime())
        }
    }

    private fun segment(event: SpeechEvent.VadSegment) {
        val start = event.segment.start
        val size = event.segment.samples.size
        event.segment.samples.fill(0f)
        val skip = event.alreadyEmitted.coerceIn(0, size)
        if (!lab) {
            if (skip > 0 && size - skip < SpeakerTurnSplit.TAIL_SAMPLES) return
            val rest = history.copy(start + skip, start + size)
            val pieces = engine.splitSpeakerTurns(rest)
            var consumed = 0
            val total = pieces.sumOf { it.size }
            for (piece in pieces) {
                consumed += piece.size
                submitPhone(piece, event.endedAt - ((total - consumed) * 1000L) / 16_000L)
            }
            if (pieces.size > 1 || pieces.firstOrNull() !== rest) rest.fill(0f)
            return
        }
        val from = start + skip
        val to = start + size
        if (skip > 0 && to - from < SpeakerTurnSplit.TAIL_SAMPLES) return
        val audio = history.copy(from, to)
        val pieces = engine.splitSpeakerTurns(audio)
        audio.fill(0f)
        var at = from
        for ((index, piece) in pieces.withIndex()) {
            val pieceEnd = if (index == pieces.lastIndex) to else at + piece.size
            val endedAt = event.endedAt - (to - pieceEnd) * 1000L / 16_000L
            if (pieceEnd - at >= RecognitionCuts.MIN_PIECE) {
                joiner.flush()
                emitRange(at, pieceEnd, endedAt)
            } else {
                joiner.add(at, (pieceEnd - at).toInt(), endedAt)
            }
            piece.fill(0f)
            at = pieceEnd
        }
    }

    private fun submitPhone(samples: FloatArray, endedAt: Long) {
        recognizer.submit(samples, endedAt, settle = {}) { spoken ->
            publish(RecognizedPiece(spoken.samples, spoken.text, endedAt, true, "", spoken.delayMs, null))
            spoken.samples.fill(0f)
        }
    }

    private fun emitRange(from: Long, to: Long, endedAt: Long) {
        if (RecognitionCuts.silent(history.copy(from, to))) return
        val padStart = (from - RecognitionCuts.PAD).coerceAtLeast(0)
        val audio = history.copy(padStart, to + RecognitionCuts.PAD)
        synchronized(lock) { held += audio; outstanding--; outstanding++ }
        val cloudRecognizer = cloudRecognizer!!
        val cuts = RecognitionCuts.cut(audio, (from - padStart).toInt(), (to - padStart).toInt())
        for ((index, cut) in cuts.withIndex()) {
            val cutEnd = endedAt - (to - padStart - cut.to) * 1000L / 16_000L
            val last = index == cuts.lastIndex
            cloudRecognizer.submit(cut, cutEnd, settle = { if (last) synchronized(lock) { audio.fill(0f); held.remove(audio) } }) { spoken ->
                deliver(spoken, cutEnd)
            }
        }
        synchronized(lock) { recount() }
        history.drop(padStart - 16_000)
    }

    private fun deliver(spoken: Spoken, endedAt: Long) {
        publish(RecognizedPiece(spoken.samples, spoken.text, endedAt, spoken.onPhone, spoken.reason, spoken.delayMs, spoken.tokens))
        spoken.samples.fill(0f)
        synchronized(lock) { recount() }
    }
}
