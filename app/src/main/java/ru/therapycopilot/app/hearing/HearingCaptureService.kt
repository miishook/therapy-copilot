package ru.therapycopilot.app.hearing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment
import ru.therapycopilot.speech.RoleClassifier
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HearingCaptureService : Service() {
    private var worker: Thread? = null
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var engine: SherpaEngine? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        val mode = runCatching { CaptureMode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: "") }.getOrDefault(CaptureMode.LISTEN)
        val source = runCatching { MicSource.valueOf(intent?.getStringExtra(EXTRA_SOURCE) ?: "") }.getOrDefault(MicSource.VOICE_RECOGNITION)
        startForeground(
            NOTIFICATION_ID,
            notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        if (!running) {
            startCapture(mode, source)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun startCapture(mode: CaptureMode, source: MicSource) {
        val root = ModelStore(this).readyRoot()
        if (root == null) {
            HearingRuntime.update { it.copy(recording = false, error = "Модели слуха не готовы.", status = "Запись не начата.") }
            stopSelf()
            return
        }
        running = true
        HearingRuntime.resetLive(mode, source)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "therapy:hearing")
            .also { it.acquire(50 * 60 * 1000L) }
        worker = thread(name = "hearing-capture") {
            var record: AudioRecord? = null
            try {
                val loaded = SherpaEngine(root)
                engine = loaded
                record = openRecorder(source)
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Микрофон не открылся")
                }
                record.startRecording()
                loop(loaded, record, mode)
            } catch (error: Exception) {
                HearingRuntime.update {
                    it.copy(recording = false, error = error.message ?: "Запись остановилась.", status = "Запись остановлена.")
                }
            } finally {
                runCatching { record?.stop() }
                record?.release()
                engine?.release()
                engine = null
                running = false
                releaseWakeLock()
                HearingRuntime.update { current ->
                    if (current.recording) current.copy(recording = false, status = "Запись остановлена.") else current
                }
            }
        }
    }

    private fun loop(engine: SherpaEngine, record: AudioRecord, mode: CaptureMode) {
        val pending = LinkedBlockingQueue<PendingSegment>()
        val enroll = ArrayList<FloatArray>()
        val enrollAudio = ArrayList<Float>()
        var decoderDone = false
        val decoder = thread(name = "hearing-decode") {
            try {
                decodeLoop(engine, mode, pending, enroll, enrollAudio) { decoderDone }
            } finally {
                decoderDone = true
            }
        }
        val buffer = ShortArray(512)
        val floats = FloatArray(512)
        var speechSamples = 0
        val started = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                for (i in 0 until read) floats[i] = buffer[i] / 32768f
                val chunk = if (read == floats.size) floats else floats.copyOf(read)
                engine.vad.acceptWaveform(chunk)
                speechSamples += enqueueReady(engine, pending, trailingSilenceMs = SILENCE_MS)
                if (mode == CaptureMode.ENROLL) {
                    val progress = (speechSamples / 16_000f / 25f).coerceAtMost(1f)
                    HearingRuntime.update { it.copy(enrollmentProgress = progress) }
                }
                if (mode == CaptureMode.ENROLL && SystemClock.elapsedRealtime() - started >= 30_000L && speechSamples >= 20 * 16_000) {
                    break
                }
            }
            engine.vad.flush()
            enqueueReady(engine, pending, trailingSilenceMs = 0)
        } finally {
            pending.put(PendingSegment.END)
            decoder.join(20_000)
        }
        if (mode == CaptureMode.ENROLL) {
            val fromSpeech = if (enrollAudio.size >= 16_000) {
                engine.embedding(enrollAudio.toFloatArray())
            } else {
                null
            }
            val print = fromSpeech ?: RoleClassifier.average(enroll)
            enrollAudio.clear()
            HearingRuntime.update {
                it.copy(
                    recording = false,
                    enrollmentEmbedding = print,
                    enrollmentProgress = 1f,
                    status = if (print == null) "Голоса мало для отпечатка. Прочитайте текст ещё раз." else "Отпечаток голоса готов.",
                )
            }
        }
    }

    private fun enqueueReady(
        engine: SherpaEngine,
        pending: LinkedBlockingQueue<PendingSegment>,
        trailingSilenceMs: Int,
    ): Int {
        var speechSamples = 0
        while (!engine.vad.empty()) {
            val segment = engine.vad.front()
            engine.vad.pop()
            val samples = segment.samples.copyOf()
            speechSamples += samples.size
            val speechEndedAt = SystemClock.elapsedRealtime() - trailingSilenceMs
            pending.put(PendingSegment(samples, speechEndedAt))
            segment.samples.fill(0f)
        }
        return speechSamples
    }

    private fun decodeLoop(
        engine: SherpaEngine,
        mode: CaptureMode,
        pending: LinkedBlockingQueue<PendingSegment>,
        enroll: MutableList<FloatArray>,
        enrollAudio: MutableList<Float>,
        stopped: () -> Boolean,
    ) {
        var nextId = 1
        while (true) {
            val item = pending.poll(200, TimeUnit.MILLISECONDS)
            if (item == null) {
                if (stopped() && pending.isEmpty()) break
                continue
            }
            if (item.end) break
            val samples = item.samples
            val duration = samples.size / 16_000f
            val text = engine.transcribe(samples)
            val latency = SystemClock.elapsedRealtime() - item.speechEndedAt
            val embedding = engine.embedding(samples)
            if (mode == CaptureMode.ENROLL) {
                if (embedding != null) enroll += embedding
                if (enrollAudio.size < 30 * 16_000) {
                    val room = 30 * 16_000 - enrollAudio.size
                    val take = minOf(room, samples.size)
                    for (i in 0 until take) enrollAudio += samples[i]
                }
            }
            val print = HearingRuntime.voicePrint
            val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
            val role = if (mode == CaptureMode.ENROLL) {
                HeardRole.SPECIALIST
            } else {
                RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds)
            }
            val utterance = LiveUtterance(nextId++, role, text.ifBlank { "…" }, duration, latency, similarity)
            HearingRuntime.update { current ->
                val kept = (current.utterances + utterance).takeLast(12)
                current.copy(
                    utterances = kept,
                    segments = current.segments + HeardSegment(role, text, duration, latency, similarity),
                    status = "Идёт запись. Последняя реплика готова за $latency мс.",
                )
            }
            samples.fill(0f)
        }
    }

    private data class PendingSegment(
        val samples: FloatArray,
        val speechEndedAt: Long,
        val end: Boolean = false,
    ) {
        companion object {
            val END = PendingSegment(FloatArray(0), 0L, end = true)
        }
    }

    private fun openRecorder(source: MicSource): AudioRecord {
        val audioSource = if (source == MicSource.MIC) {
            MediaRecorder.AudioSource.MIC
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val min = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            audioSource,
            16_000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, 16_000 * 2 * 3),
        )
        val manager = getSystemService(AudioManager::class.java)
        manager.mode = AudioManager.MODE_NORMAL
        val builtIn = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtIn != null) {
            record.preferredDevice = builtIn
        }
        return record
    }

    private fun stopCapture() {
        running = false
        worker?.join(20_000)
        worker = null
        releaseWakeLock()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Запись слуха", NotificationManager.IMPORTANCE_LOW),
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Идёт учебная запись")
            .setContentText("Микрофон включён. Звук не сохраняется.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "ru.therapycopilot.app.STOP_HEARING"
        const val EXTRA_MODE = "mode"
        const val EXTRA_SOURCE = "source"
        private const val CHANNEL_ID = "hearing"
        private const val NOTIFICATION_ID = 17
        private const val SILENCE_MS = 350
    }
}
