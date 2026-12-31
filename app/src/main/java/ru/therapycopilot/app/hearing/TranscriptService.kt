package ru.therapycopilot.app.hearing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.SessionJournal
import ru.therapycopilot.speech.TranscriptJournal
import kotlin.concurrent.thread

/** Transcribes finished encrypted portions on the phone. Network is not used. */
class TranscriptService : Service() {
    @Volatile private var running = false
    @Volatile private var epoch = 0
    @Volatile private var startedGeneration = -1
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        val gigaam = RecognitionSettings(this).engine() == RecognitionEngine.GIGAAM
        if (gigaam && running && worker?.isAlive == true && startedGeneration == GigaamLiveBus.generation) {
            return START_NOT_STICKY
        }
        startedGeneration = GigaamLiveBus.generation
        epoch += 1
        val mine = epoch
        running = true
        if (worker?.isAlive != true) {
            worker = thread(name = "session-transcript") { runEpoch(mine) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.join(20_000)
        super.onDestroy()
    }

    private fun runEpoch(start: Int) {
        var mine = start
        while (true) {
            loop { running && epoch == mine }
            if (epoch == mine) break
            mine = epoch
            running = true
        }
        running = false
        TranscriptRuntime.update { it.copy(running = false) }
        stopSelf()
    }

    private fun loop(stillRunning: () -> Boolean = { running }) {
        if (RecognitionSettings(this).engine() == RecognitionEngine.GIGAAM) {
            GigaamLiveRunner(this).run(stillRunning)
            return
        }
        val files = SessionFiles(this, SessionFiles(this).id())
        var engine: SherpaEngine? = null
        try {
            while (stillRunning()) {
                val session = files.snapshot()
                if (session == null) break
                val transcript = TranscriptJournal.parse(files.transcriptText())
                val next = TranscriptJournal.nextChunk(session.chunks, transcript.done)
                publish(files, if (next == null) "Расшифровка не отстаёт." else "Расшифровываю запись…")
                if (next == null) {
                    if (!session.open) break
                    Thread.sleep(500)
                    continue
                }
                val root = ModelStore(this).readyRoot()
                if (root == null) {
                    publish(files, "Модели слуха не готовы, расшифровка ждёт.")
                    Thread.sleep(1_000)
                    continue
                }
                if (engine == null) engine = SherpaEngine(root)
                val pcm = files.readChunk(next)
                val samples = floats(pcm)
                pcm.fill(0)
                val heard = recognize(samples, engine, stillRunning)
                val text = heard.first
                val note = heard.second
                val duration = samples.size / 16_000f
                val embedding = engine.embedding(samples)
                val print = HearingRuntime.voicePrint ?: VoicePrintStore(this).current()?.also { HearingRuntime.voicePrint = it }
                val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
                val role = TranscriptJournal.roleTitle(
                    RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds),
                )
                samples.fill(0f)
                val journal = files.journalPlain()
                val at = SessionJournal.samplesBefore(journal, next)
                val updated = TranscriptJournal.add(
                    files.transcriptText(), next, at, SessionJournal.chunkSamples(journal, next), role, text, note,
                )
                files.writeTranscript(updated)
                publish(files, "Расшифровываю запись…")
            }
        } catch (_: Exception) {
            TranscriptRuntime.update { it.copy(status = "Расшифровка остановилась. Откройте запись сессии ещё раз.") }
        } finally {
            engine?.release()
        }
    }

    private fun publish(files: SessionFiles, status: String) {
        val session = files.snapshot()
        val transcript = TranscriptJournal.parse(files.transcriptText())
        val recorded = maxOf(session?.samples ?: 0L, SessionRuntime.state.value.capturedSamples)
        TranscriptRuntime.update {
            it.copy(
                running = true,
                status = status,
                lagSeconds = TranscriptJournal.lagSeconds(recorded, transcript.samples),
                lines = transcript.lines.filter { line -> line.text.isNotBlank() },
            )
        }
    }

    private var safetyLocked = false

    private fun recognize(samples: FloatArray, engine: SherpaEngine, stillRunning: () -> Boolean): Pair<String, String> {
        val cloud = CloudSpeechRuntime.get(this)
        if (safetyLocked || cloud.safetyLocked()) {
            safetyLocked = true
            return engine.transcribe(samples) to "распознано на телефоне. Сигнал безопасности, звук не отправляется."
        }
        if (!cloud.hasKey()) return engine.transcribe(samples) to "распознано на телефоне. Нет ключа GigaChat."
        val padded = if (samples.size < 32_000) samples.copyOf(32_000) else samples
        val wav = ru.therapycopilot.speech.Wav.encode(padded)
        if (padded !== samples) padded.fill(0f)
        return try {
            val answer = cloud.transcribe(wav) { !stillRunning() }
            if (ru.therapycopilot.hint.safety.SafetyDetector.matches(answer.text)) {
                safetyLocked = true
            }
            answer.text to ""
        } catch (error: Exception) {
            val reason = (error as? ru.therapycopilot.speech.CloudSpeechException)?.message ?: "GigaChat не распознал запись."
            engine.transcribe(samples) to "распознано на телефоне. $reason"
        } finally {
            wav.fill(0)
        }
    }

    private fun floats(pcm: ByteArray): FloatArray {
        val samples = FloatArray(pcm.size / 2)
        for (i in samples.indices) {
            val lo = pcm[i * 2].toInt() and 0xff
            val hi = pcm[i * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            samples[i] = value / 32768f
        }
        return samples
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Расшифровка", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Идёт расшифровка")
            .setContentText(
                if (RecognitionSettings(this).engine() == RecognitionEngine.GIGAAM) {
                    "Звук расшифровывается на телефоне."
                } else {
                    "Звук для расшифровки отправляется в GigaChat."
                },
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    private companion object {
        const val CHANNEL_ID = "transcript"
        const val NOTIFICATION_ID = 19
    }
}
