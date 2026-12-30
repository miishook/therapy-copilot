package ru.therapycopilot.app.hearing

import android.content.Context
import io.grpc.Status
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.salute.SaluteAuth
import ru.therapycopilot.salute.SaluteCall
import ru.therapycopilot.salute.SaluteException
import ru.therapycopilot.salute.SaluteGrpc
import ru.therapycopilot.salute.SaluteListener
import ru.therapycopilot.salute.SaluteProto
import ru.therapycopilot.salute.SaluteResponse
import ru.therapycopilot.salute.StreamSession
import ru.therapycopilot.salute.saluteStatusMessage
import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.StreamLag
import ru.therapycopilot.speech.TranscriptJournal
import java.util.concurrent.ConcurrentLinkedQueue

/** Streams captured PCM to SaluteSpeech. GigaChat is not called for each piece of audio. */
class SaluteTranscriptRunner(private val context: Context) {
    private val events = ConcurrentLinkedQueue<SaluteResponse>()
    @Volatile private var closed: Status? = null
    private var speechStartedNanos = 0L
    private var firstPartialMs = 0
    private var finalLagMs = 0
    private var safetyLocked = false

    fun run(stillRunning: () -> Boolean) {
        val settings = RecognitionSettings(context)
        val files = SessionFiles(context)
        val session = StreamSession()
        val saved = TranscriptJournal.parse(files.transcriptText())
        session.transcript().restore(saved.lines, saved.lines.lastOrNull()?.atSamples ?: 0L)
        val auth = SaluteAuth(http = SaluteTls.httpClient(context))
        val grpc = SaluteGrpc(SaluteTls.pem(context))
        var call: SaluteCall? = null
        var tokenExpires = 0L
        var engine: SherpaEngine? = null
        try {
            while (stillRunning()) {
                val snap = files.snapshot()
                if (snap == null) break
                val key = settings.saluteKeys.readKey()
                if (key.isNullOrBlank()) {
                    publish(session, "Нет ключа SaluteSpeech. Сохраните его на главном экране.", "нет ключа")
                    if (!snap.open && !StreamAudioBus.active) break
                    Thread.sleep(500)
                    continue
                }
                if (safetyLocked) {
                    publish(session, "Сигнал безопасности. Звук в SaluteSpeech больше не отправляется.", "остановлено")
                    if (!snap.open && !StreamAudioBus.active) break
                    Thread.sleep(400)
                    continue
                }
                if (call == null || closed != null || session.tokenNeedsRefresh(tokenExpires, System.currentTimeMillis())) {
                    call?.let { runCatching { it.finish() } }
                    if (closed != null && closed?.code != Status.Code.OK) {
                        session.onDisconnect(stopping = false)
                    }
                    closed = null
                    events.clear()
                    val token = auth.token(key, settings.scope())
                    tokenExpires = token.expiresAtMillis
                    val origin = session.processedEndSample
                    StreamAudioBus.sentSamples = origin
                    session.beginStream(origin)
                    call = grpc.open(token.accessToken, object : SaluteListener {
                        override fun onResponse(response: SaluteResponse) {
                            events += response
                        }
                        override fun onClosed(status: Status) {
                            closed = status
                        }
                    })
                    publish(session, "SaluteSpeech слушает поток.", "соединено")
                }
                drain(session, files, engine ?: ModelStore(context).readyRoot()?.let { SherpaEngine(it).also { created -> engine = created } })
                val chunk = StreamAudioBus.window.read(StreamAudioBus.sentSamples, 1_600)
                if (chunk != null) {
                    val offered = StreamAudioBus.lastCaptureNanos
                    call.send(SaluteProto.audioRequest(chunk))
                    StreamAudioBus.sentSamples += chunk.size / 2
                    StreamAudioBus.lastSendNanos = System.nanoTime()
                    if (offered > 0L) {
                        StreamAudioBus.lastQueueWaitMs = StreamLag.millis(offered, StreamAudioBus.lastSendNanos)
                    }
                    chunk.fill(0)
                    val keepFrom = (StreamAudioBus.sentSamples - 45L * 16_000L).coerceAtLeast(0)
                    StreamAudioBus.window.forgetBefore(minOf(keepFrom, snap.samples))
                } else if (!snap.open && !StreamAudioBus.active && StreamAudioBus.sentSamples >= StreamAudioBus.capturedSamples) {
                    call.finish()
                    val deadline = System.nanoTime() + 4_000_000_000L
                    while (closed == null && System.nanoTime() < deadline) {
                        drain(session, files, engine)
                        Thread.sleep(40)
                    }
                    drain(session, files, engine)
                    if (session.processedEndSample + 16_000 < StreamAudioBus.capturedSamples) {
                        session.transcript().showGap(session.processedEndSample, "часть записи не расшифрована")
                        persist(files, session)
                    }
                    break
                } else {
                    Thread.sleep(20)
                }
                publish(session, "SaluteSpeech слушает поток.", if (closed == null) "соединено" else "обрыв")
            }
        } catch (error: Exception) {
            val message = (error as? SaluteException)?.userMessage ?: "Распознавание SaluteSpeech остановилось."
            publish(session, message, "ошибка")
        } finally {
            runCatching { call?.finish() }
            engine?.release()
        }
    }

    private fun drain(session: StreamSession, files: SessionFiles, engine: SherpaEngine?) {
        while (true) {
            val response = events.poll() ?: break
            val heard = response.transcription ?: continue
            if (!heard.eou) {
                if (speechStartedNanos == 0L) speechStartedNanos = System.nanoTime()
                if (firstPartialMs == 0 && speechStartedNanos > 0L) {
                    firstPartialMs = StreamLag.millis(speechStartedNanos, System.nanoTime())
                }
                session.onPartial(heard.text, heard.startMs)
            } else {
                val role = roleFor(session, heard.startMs, heard.processedEndMs, engine)
                val note = if (SafetyDetector.matches(heard.text)) {
                    safetyLocked = true
                    "сигнал безопасности"
                } else {
                    ""
                }
                if (session.onFinal(heard.text, heard.startMs, heard.processedEndMs, role, note)) {
                    persist(files, session, heard.processedEndMs)
                }
                if (speechStartedNanos > 0L) finalLagMs = StreamLag.millis(speechStartedNanos, System.nanoTime())
                speechStartedNanos = 0L
            }
        }
    }

    private fun roleFor(session: StreamSession, startMs: Long, endMs: Long, engine: SherpaEngine?): String {
        if (engine == null) return "неясно"
        val from = session.transcript().lastFinalEndSample().coerceAtLeast(0)
        val length = ((endMs - startMs) * 16).toInt().coerceAtLeast(1)
        val pcm = StreamAudioBus.window.read(from, length) ?: return "неясно"
        val samples = FloatArray(pcm.size / 2) { index ->
            val lo = pcm[index * 2].toInt() and 0xff
            val hi = pcm[index * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            value / 32768f
        }
        pcm.fill(0)
        val embedding = engine.embedding(samples)
        val print = HearingRuntime.voicePrint ?: VoicePrintStore(context).current()
        val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
        val duration = samples.size / 16_000f
        samples.fill(0f)
        return TranscriptJournal.roleTitle(RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds))
    }

    private fun persist(files: SessionFiles, session: StreamSession, processedEndMs: Long = 0) {
        var text = TranscriptJournal.empty()
        val lines = session.transcript().finals()
        lines.forEachIndexed { index, line ->
            val next = lines.getOrNull(index + 1)?.atSamples ?: (line.atSamples + processedEndMs * 16)
            val samples = (next - line.atSamples).toInt().coerceAtLeast(0)
            text = TranscriptJournal.add(text, "live-$index", line.atSamples, samples, line.role, line.text, line.note)
        }
        files.writeTranscript(text)
    }

    private fun publish(session: StreamSession, status: String, connection: String) {
        val captured = StreamAudioBus.capturedSamples
        val processed = session.processedEndSample
        TranscriptRuntime.update {
            it.copy(
                running = true,
                status = status,
                lagSeconds = StreamLag.recognitionLagSeconds(captured, processed),
                lines = session.transcript().visible(),
                engine = "SaluteSpeech",
                connection = connection,
                processedSeconds = (processed / 16_000L).toInt(),
                unsentSeconds = StreamLag.unsentSeconds(captured, StreamAudioBus.sentSamples),
                reconnects = session.reconnects,
                errors = session.errors,
                sendLagMs = if (StreamAudioBus.lastSendNanos > 0L && StreamAudioBus.lastCaptureNanos > 0L) {
                    StreamLag.millis(StreamAudioBus.lastCaptureNanos, StreamAudioBus.lastSendNanos)
                } else {
                    0
                },
                firstPartialMs = firstPartialMs,
                finalLagMs = finalLagMs,
                queueWaitMs = StreamAudioBus.lastQueueWaitMs,
            )
        }
    }
}
