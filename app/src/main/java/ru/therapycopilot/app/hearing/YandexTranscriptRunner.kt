package ru.therapycopilot.app.hearing

import android.content.Context
import io.grpc.Status
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.StreamLag
import ru.therapycopilot.speech.TranscriptJournal
import ru.therapycopilot.speechkit.EventKind
import ru.therapycopilot.speechkit.SpeechkitCall
import ru.therapycopilot.speechkit.SpeechkitEvent
import ru.therapycopilot.speechkit.SpeechkitException
import ru.therapycopilot.speechkit.SpeechkitGrpc
import ru.therapycopilot.speechkit.SpeechkitListener
import ru.therapycopilot.speechkit.SpeechkitProto
import ru.therapycopilot.speechkit.StreamRotation
import ru.therapycopilot.speechkit.speechkitStatusMessage
import java.util.concurrent.ConcurrentLinkedQueue

/** Streams captured PCM to Yandex SpeechKit. GigaChat is not used for this audio. */
class YandexTranscriptRunner(private val context: Context) {
    private data class Incoming(val sessionId: String, val event: SpeechkitEvent)

    private val events = ConcurrentLinkedQueue<Incoming>()
    @Volatile private var closed: Status? = null
    @Volatile private var activeSession = ""
    private val live = ru.therapycopilot.speech.LiveTranscript()
    private val lagSamples = ArrayList<Int>()
    private var streamNumber = 0
    private var plannedRotations = 0
    private var reconnects = 0
    private var errors = 0
    private var gaps = 0
    private var firstPartialMs: Int? = null
    private var finalLagMs: Int? = null
    private var speechStartedNanos = 0L
    private var receivedMs = 0L
    private var partialMs = 0L
    private var sessionOriginSample = 0L
    private var lastFinalMs = 0L
    private var lastSimilarity: Float? = null
    private var sessionBytes = 0
    private var sessionStartedNanos = 0L
    private var lastAudioNanos = 0L
    private var safetyLocked = false
    private var permanentError: String? = null
    private var partialCount = 0
    private var finalCount = 0
    private var refinementCount = 0
    private var timedWords = 0
    private var savedCount = 0
    private var savedChars = 0
    private var normalizedSaved = 0
    private var partialShownNanos = 0L
    private var displayLagMs = -1
    private var refinementApplied = 0
    private var refinementMissed = 0
    private val eventTrace = ArrayList<String>()
    private var decodedEvents = 0

    fun run(stillRunning: () -> Boolean) {
        val settings = RecognitionSettings(context)
        val files = SessionFiles(context, SessionFiles(context).id())
        live.restore(TranscriptJournal.parse(files.transcriptText()).lines, 0L)
        startVoiceWorker(files)
        val grpc = SpeechkitGrpc()
        var call: SpeechkitCall? = null
        var engine: SherpaEngine? = null
        try {
            while (stillRunning()) {
                val snap = files.snapshot() ?: break
                val key = settings.yandexKeys.readKey()
                if (key.isNullOrBlank()) {
                    publish("Нет API-ключа Yandex SpeechKit.", "нет ключа")
                    if (!snap.open && !StreamAudioBus.active) break
                    Thread.sleep(500)
                    continue
                }
                permanentError?.let {
                    publish(it, "ошибка")
                    if (!snap.open && !StreamAudioBus.active) break
                    Thread.sleep(800)
                    continue
                }
                if (safetyLocked) {
                    publish("Сигнал безопасности. Звук в Yandex SpeechKit больше не отправляется.", "остановлено")
                    if (!snap.open && !StreamAudioBus.active) break
                    Thread.sleep(400)
                    continue
                }
                val paused = !StreamAudioBus.active && snap.open
                if (paused) {
                    if (call != null) {
                        finishSession(call, files, engine)
                        call = null
                        DiarizationPass.request(context, thenRoles = true, finishing = false)
                    }
                    val stored = TranscriptJournal.parse(files.transcriptText()).lines
                    if (stored.isNotEmpty()) live.restore(stored, live.lastFinalEndSample())
                    publish("Запись приостановлена.", "пауза")
                    Thread.sleep(200)
                    continue
                }
                if (call == null || closed != null) {
                    if (closed != null && closed?.code != Status.Code.OK) {
                        val mapped = speechkitStatusMessage(closed!!.code, closed!!.description)
                        errors += 1
                        if (mapped.permanent) {
                            permanentError = mapped.userMessage
                            publish(mapped.userMessage, "ошибка")
                            continue
                        }
                        reconnects += 1
                        live.showGap(meetingProcessedSample(), "связь с Yandex SpeechKit оборвалась")
                        persist(files)
                    }
                    closed = null
                    call?.finish()
                    streamNumber += 1
                    activeSession = "s$streamNumber"
                    sessionOriginSample = StreamAudioBus.sentSamples
                    lastFinalMs = 0L
                    sessionBytes = 0
                    sessionStartedNanos = System.nanoTime()
                    val sessionId = activeSession
                    call = grpc.open(key, object : SpeechkitListener {
                        override fun onEvent(event: SpeechkitEvent) {
                            events += Incoming(sessionId, event)
                        }
                        override fun onClosed(status: Status) {
                            closed = status
                        }
                    })
                    publish("Yandex SpeechKit слушает поток.", "активно")
                }
                drain(files, engine ?: ModelStore(context).readyRoot()?.let { SherpaEngine(it).also { created -> engine = created } })
                maybeCatchUp()
                val want = if (!snap.open && !StreamAudioBus.active) SpeechkitProto.CHUNK_BYTES / 2 else SpeechkitProto.CHUNK_BYTES / 2
                val chunk = StreamAudioBus.window.read(StreamAudioBus.sentSamples, want)
                val ready = chunk != null && (chunk.size >= SpeechkitProto.CHUNK_BYTES || (!snap.open && !StreamAudioBus.active && chunk.size >= 2))
                if (ready && chunk != null) {
                    val offered = StreamAudioBus.lastCaptureNanos
                    call!!.send(SpeechkitProto.audioChunk(chunk))
                    StreamAudioBus.sentSamples += chunk.size / 2
                    sessionBytes += chunk.size
                    StreamAudioBus.lastSendNanos = System.nanoTime()
                    lastAudioNanos = StreamAudioBus.lastSendNanos
                    if (offered > 0L) StreamAudioBus.lastQueueWaitMs = StreamLag.millis(offered, StreamAudioBus.lastSendNanos)
                    chunk.fill(0)
                    val sentMs = (StreamAudioBus.sentSamples - sessionOriginSample) * 1000L / 16_000L
                    val pauseMs = if (lastAudioNanos == 0L) 0L else 0L
                    if (StreamRotation.shouldRotate(sentMs, sessionBytes, pauseMs = recentPauseMs(), force = false)) {
                        plannedRotations += 1
                        finishSession(call, files, engine)
                        call = null
                    }
                } else if (!snap.open && !StreamAudioBus.active) {
                    finishSession(call, files, engine)
                    call = null
                    if (meetingProcessedSample() + 16_000 < StreamAudioBus.capturedSamples) {
                        live.showGap(meetingProcessedSample(), "часть записи не расшифрована")
                        persist(files)
                        gaps += 1
                    }
                    DiarizationPass.request(context, thenRoles = true, finishing = true)
                    break
                } else {
                    Thread.sleep(40)
                }
                publish("Yandex SpeechKit слушает поток.", if (closed == null) "активно" else "обрыв")
            }
        } catch (error: Exception) {
            val message = (error as? SpeechkitException)?.userMessage ?: "Распознавание Yandex SpeechKit остановилось."
            errors += 1
            publish(message, "ошибка")
        } finally {
            runCatching { call?.finish() }
            grpc.shutdown()
            engine?.release()
            voiceRunning = false
        }
    }

    private data class VoiceJob(
        val id: String,
        val at: Long,
        val end: Long,
        val originMs: Long,
        val words: List<ru.therapycopilot.speechkit.SpeechkitWord>,
    )

    private val voiceJobs = java.util.concurrent.ConcurrentLinkedQueue<VoiceJob>()
    @Volatile private var voiceRunning = false

    private fun startVoiceWorker(files: SessionFiles) {
        if (voiceRunning) return
        voiceRunning = true
        Thread({
            val root = ModelStore(context).readyRoot()
            val voiceEngine = root?.let { SherpaEngine(it) }
            try {
                while (voiceRunning || voiceJobs.isNotEmpty()) {
                    val job = voiceJobs.poll()
                    if (job == null) {
                        Thread.sleep(40)
                        continue
                    }
                    if (voiceEngine == null) continue
                    if (MeetingSpeakers.refineStatus == "идёт") {
                        voiceJobs += job
                        Thread.sleep(80)
                        continue
                    }
                    MeetingSpeakers.busy = true
                    try {
                        labelVoice(job, voiceEngine, files)
                    } finally {
                        MeetingSpeakers.busy = false
                    }
                }
            } finally {
                voiceEngine?.release()
            }
        }, "session-voice").start()
    }

    private fun offerVoice(id: String, at: Long, end: Long, originMs: Long, words: List<ru.therapycopilot.speechkit.SpeechkitWord>, files: SessionFiles) {
        if (voiceJobs.size >= 8) return
        voiceJobs += VoiceJob(id, at, end, originMs, words)
    }

    private fun labelVoice(job: VoiceJob, engine: SherpaEngine, files: SessionFiles) {
        val span = ru.therapycopilot.speech.RoleAudio.span(job.at, job.end, StreamAudioBus.capturedSamples)
        val length = (span.second - span.first).toInt().coerceAtLeast(1)
        val pcm = StreamAudioBus.window.read(span.first, length) ?: readSession(files, span.first, length) ?: return
        val samples = FloatArray(pcm.size / 2) { index ->
            val lo = pcm[index * 2].toInt() and 0xff
            val hi = pcm[index * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            value / 32768f
        }
        pcm.fill(0)
        val print = HearingRuntime.voicePrint ?: VoicePrintStore(context).current()
        val originalLong = job.end - job.at >= SpeakerAnalysis.MIN_PROFILE
        val guess = SpeakerAnalysis.guess(samples, engine::embedding, print, updateProfiles = originalLong)
        samples.fill(0f)
        lastSimilarity = guess.similarity.takeIf { print != null }
        val line = live.finals().firstOrNull { it.id == job.id } ?: return
        val split = SpeakerAnalysis.splitLine(line, job.words, guess, job.originMs)
        if (split != null) live.replaceFinal(job.id, split)
        else live.assignSpeaker(job.id, guess.speakerId, guess.mixed, SpeakerAnalysis.voiceMark(guess.similarity, print != null))
        persist(files)
        publish(TranscriptRuntime.state.value.status, TranscriptRuntime.state.value.connection)
    }

    private fun recentPauseMs(): Long {
        val tail = StreamAudioBus.window.read((StreamAudioBus.capturedSamples - 6_400).coerceAtLeast(0), 6_400) ?: return 0L
        var energy = 0.0
        var count = 0
        var i = 0
        while (i + 1 < tail.size) {
            val value = (tail[i].toInt() and 0xff) or (tail[i + 1].toInt() shl 8)
            val signed = if (value > 32767) value - 65536 else value
            energy += signed.toDouble() * signed
            count += 1
            i += 2
        }
        tail.fill(0)
        val rms = if (count == 0) 0.0 else kotlin.math.sqrt(energy / count)
        return if (rms < 700.0) 400L else 0L
    }

    private fun maybeCatchUp() {
        val behind = StreamAudioBus.capturedSamples - StreamAudioBus.sentSamples
        if (behind <= 8L * 16_000L) return
        live.showGap(StreamAudioBus.sentSamples, "отправка отстаёт, аудио не пропускается")
        gaps += 1
    }

    private fun finishSession(call: SpeechkitCall?, files: SessionFiles, engine: SherpaEngine?) {
        call?.finish()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (closed == null && System.nanoTime() < deadline) {
            drain(files, engine)
            Thread.sleep(40)
        }
        drain(files, engine)
        closed = null
    }

    private fun drain(files: SessionFiles, engine: SherpaEngine?) {
        while (true) {
            val incoming = events.poll() ?: break
            val event = incoming.event
            receivedMs = event.cursors.receivedDataMs
            partialMs = event.cursors.partialTimeMs
            rememberEvent(event)
            when (event.kind) {
                EventKind.PARTIAL -> {
                    partialCount += 1
                    if (event.text.isBlank()) continue
                    if (speechStartedNanos == 0L) speechStartedNanos = System.nanoTime()
                    firstPartialMs = -1
                    val at = sessionOriginSample + event.startMs * 16
                    live.showPartial(at, event.text)
                    partialShownNanos = System.nanoTime()
                    publish(TranscriptRuntime.state.value.status.ifBlank { "Yandex SpeechKit слушает поток." }, "активно")
                }
                EventKind.FINAL -> {
                    finalCount += 1
                    timedWords += event.words.size
                    val cursorEnd = maxOf(event.cursors.finalTimeMs, event.cursors.eouTimeMs, event.endMs)
                    val span = ru.therapycopilot.speech.RoleAudio.cursorSpan(event.startMs, event.endMs, lastFinalMs, cursorEnd)
                    lastFinalMs = maxOf(lastFinalMs, span.second)
                    val at = sessionOriginSample + span.first * 16
                    val end = sessionOriginSample + span.second * 16
                    val note = if (SafetyDetector.matches(event.text)) {
                        safetyLocked = true
                        "сигнал безопасности"
                    } else {
                        ""
                    }
                    if (live.showFinal(incoming.sessionId, event.finalIndex, at, end, "неясно", event.text, note)) {
                        persist(files)
                        val saved = live.finals().lastOrNull { it.text == event.text.trim() || it.rawText == event.text.trim() }
                        if (saved != null) offerVoice(saved.id, at, end, event.startMs, event.words, files)
                    }
                    publish(TranscriptRuntime.state.value.status.ifBlank { "Yandex SpeechKit слушает поток." }, "активно")
                    if (speechStartedNanos > 0L) finalLagMs = StreamLag.millis(speechStartedNanos, System.nanoTime())
                    speechStartedNanos = 0L
                    lagSamples += StreamLag.recognitionLagSeconds(StreamAudioBus.capturedSamples, meetingProcessedSample())
                }
                EventKind.FINAL_REFINEMENT -> {
                    refinementCount += 1
                    if (live.refine(incoming.sessionId, event.finalIndex, event.text)) {
                        refinementApplied += 1
                if (eventTrace.isNotEmpty()) eventTrace[eventTrace.lastIndex] = eventTrace.last() + ":applied"
                        persist(files)
                        publish(TranscriptRuntime.state.value.status.ifBlank { "Yandex SpeechKit слушает поток." }, "активно")
                    } else {
                        refinementMissed += 1
                        if (eventTrace.isNotEmpty()) eventTrace[eventTrace.lastIndex] = eventTrace.last() + ":missed"
                    }
                }
                EventKind.STATUS, EventKind.OTHER -> Unit
            }
        }
    }

    private fun roleFor(at: Long, end: Long, engine: SherpaEngine, files: SessionFiles): String {
        val span = ru.therapycopilot.speech.RoleAudio.span(at, end, StreamAudioBus.capturedSamples)
        val length = (span.second - span.first).toInt().coerceAtLeast(1)
        val pcm = StreamAudioBus.window.read(span.first, length) ?: readSession(files, span.first, length) ?: return "неясно"
        val samples = FloatArray(pcm.size / 2) { index ->
            val lo = pcm[index * 2].toInt() and 0xff
            val hi = pcm[index * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            value / 32768f
        }
        pcm.fill(0)
        val embedding = engine.embedding(samples)
        val print = HearingRuntime.voicePrint ?: VoicePrintStore(context).current()?.also { HearingRuntime.voicePrint = it }
        val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
        lastSimilarity = similarity
        val duration = samples.size / 16_000f
        samples.fill(0f)
        return TranscriptJournal.roleTitle(RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds))
    }

    private fun readSession(files: SessionFiles, from: Long, samples: Int): ByteArray? {
        val journal = files.journalPlain()
        val snap = files.snapshot() ?: return null
        var cursor = 0L
        val out = ByteArray(samples * 2)
        var written = 0
        for (name in snap.chunks) {
            val count = ru.therapycopilot.speech.SessionJournal.chunkSamples(journal, name)
            val chunkStart = cursor
            val chunkEnd = cursor + count
            cursor = chunkEnd
            if (chunkEnd <= from || chunkStart >= from + samples) continue
            val pcm = files.readChunk(name)
            val localFrom = ((from - chunkStart).coerceAtLeast(0)).toInt()
            val localTo = minOf(count, (from + samples - chunkStart).toInt())
            val bytes = (localTo - localFrom) * 2
            if (bytes > 0 && localFrom * 2 + bytes <= pcm.size) {
                pcm.copyInto(out, written, localFrom * 2, localFrom * 2 + bytes)
                written += bytes
            }
            pcm.fill(0)
        }
        return if (written >= 2) out.copyOf(written) else null
    }

    private fun meetingProcessedSample(): Long = sessionOriginSample + partialMs * 16

    private fun persist(files: SessionFiles) {
        val merged = files.saveTranscript(live.finals())
        if (merged.size > live.finals().count { !it.partial }) {
            live.restore(merged, live.lastFinalEndSample())
        }
        savedCount = merged.count { it.text.isNotBlank() }
        savedChars = merged.sumOf { it.text.length }
        normalizedSaved = merged.count { it.rawText.isNotBlank() && it.text != it.rawText }
    }

    private fun publish(status: String, connection: String) {
        val captured = StreamAudioBus.capturedSamples
        val processed = meetingProcessedSample()
        val lag = if (partialMs <= 0L && receivedMs <= 0L) -1 else StreamLag.recognitionLagSeconds(captured, processed)
        if (partialShownNanos > 0L) displayLagMs = StreamLag.millis(partialShownNanos, System.nanoTime())
        TranscriptRuntime.update {
            it.copy(
                running = true,
                status = status,
                lagSeconds = lag,
                lines = live.visible(),
                engine = "Yandex SpeechKit",
                connection = connection,
                processedSeconds = (processed / 16_000L).toInt(),
                unsentSeconds = StreamLag.unsentSeconds(captured, StreamAudioBus.sentSamples),
                reconnects = reconnects,
                errors = errors,
                sendLagMs = if (StreamAudioBus.lastSendNanos > 0L && StreamAudioBus.lastCaptureNanos > 0L) {
                    StreamLag.millis(StreamAudioBus.lastCaptureNanos, StreamAudioBus.lastSendNanos)
                } else {
                    -1
                },
                firstPartialMs = firstPartialMs ?: -1,
                finalLagMs = finalLagMs ?: -1,
                queueWaitMs = StreamAudioBus.lastQueueWaitMs,
                streamNumber = streamNumber,
                plannedRotations = plannedRotations,
                gaps = gaps,
                receivedSeconds = (receivedMs / 1000L).toInt(),
                report = report(lag),
                voiceSimilarity = lastSimilarity?.let { "%.2f".format(it) } ?: "нет данных",
                speakerGroups = MeetingSpeakers.tracker.speakerCount(),
                currentSpeaker = MeetingSpeakers.currentSpeaker,
                voiceBusy = MeetingSpeakers.busy,
                calibrated = HearingRuntime.voicePrint != null || VoicePrintStore(context).current() != null,
                embedMs = MeetingSpeakers.embedMs,
                speakerChanges = MeetingSpeakers.tracker.changes,
                refineStatus = MeetingSpeakers.refineStatus,
                unknownLines = live.finals().count { it.text.isNotBlank() && (it.speakerId.isBlank() || it.speakerId == "UNKNOWN" || it.mixed) },
                voiceDecision = MeetingSpeakers.lastDecision,
                partialCount = partialCount,
                finalCount = finalCount,
                refinementCount = refinementCount,
                timedWords = timedWords,
                embedCount = MeetingSpeakers.embedCount,
                shownLines = live.visible().count { it.text.isNotBlank() },
                longestLineMs = live.finals().maxOfOrNull { line ->
                    (((line.endSamples - line.atSamples).coerceAtLeast(0)) * 1000L / 16_000L).toInt()
                } ?: 0,
                experiment = ExperimentRuntime.state,
                savedLines = savedCount,
                savedChars = savedChars,
                displayLagMs = displayLagMs,
                audioSeconds = ((SessionFiles(context).snapshot()?.samples ?: 0L) / 16_000L).toInt(),
                lastLineMs = live.finals().maxOfOrNull { (it.endSamples * 1000L / 16_000L).toInt() } ?: -1,
                refinementApplied = refinementApplied,
                refinementMissed = refinementMissed,
                normalizedSaved = normalizedSaved,
                liveSession = true,
                decodedEvents = decodedEvents,
                processedLines = live.finals().count { it.text.isNotBlank() },
                eventTrace = eventTrace.takeLast(12).joinToString(" | "),
            )
        }
    }

    private fun rememberEvent(event: SpeechkitEvent) {
        decodedEvents += 1
        eventTrace += "$decodedEvents:${event.kind}:idx=${event.finalIndex}:tag=${event.channelTag.ifBlank { "-" }}:${event.startMs}-${event.endMs}:chars=${event.text.length}"
    }

    private fun report(lag: Int): String {
        if (lagSamples.isEmpty()) return "нет данных"
        val sorted = lagSamples.sorted()
        val median = sorted[sorted.size / 2]
        val p95 = sorted[((sorted.size - 1) * 95) / 100]
        return "медиана $median с, 95% $p95 с, максимум ${sorted.last()} с, сейчас $lag с"
    }
}
