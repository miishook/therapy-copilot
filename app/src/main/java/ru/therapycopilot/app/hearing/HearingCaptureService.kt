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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import ru.therapycopilot.speech.SpeakerTurnSplit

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
                keepBuiltInMic(record)
                loop(loaded, record, mode)
            } catch (error: Exception) {
                HearingRuntime.update {
                    it.copy(
                        recording = false,
                        speaking = false,
                        error = error.message ?: "Запись остановилась.",
                        status = "Запись остановлена.",
                    )
                }
            } finally {
                runCatching { record?.stop() }
                record?.release()
                engine?.release()
                engine = null
                running = false
                releaseWakeLock()
                HearingRuntime.update { current ->
                    current.copy(recording = false, speaking = false, status = if (current.recording) "Запись остановлена." else current.status)
                }
            }
        }
    }

    private fun loop(engine: SherpaEngine, record: AudioRecord, mode: CaptureMode) {
        val pending = LinkedBlockingQueue<PendingSegment>()
        val enroll = ArrayList<FloatArray>()
        val enrollAudio = ArrayList<Float>()
        val openSpeech = ArrayList<Float>()
        val openEmitted = AtomicInteger(0)
        var openActive = false
        val checkQueued = AtomicBoolean(false)
        var decoderDone = false
        val decoder = thread(name = "hearing-decode") {
            try {
                decodeLoop(engine, mode, pending, enroll, enrollAudio, openSpeech, openEmitted, checkQueued) { decoderDone }
            } finally {
                decoderDone = true
            }
        }
        val buffer = ShortArray(512)
        val floats = FloatArray(512)
        var speechSamples = 0
        var lastSpeaking = false
        val started = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                for (i in 0 until read) floats[i] = buffer[i] / 32768f
                val chunk = if (read == floats.size) floats else floats.copyOf(read)
                if (HearingRuntime.playbackActive) {
                    if (lastSpeaking) {
                        lastSpeaking = false
                        HearingRuntime.update { it.copy(speaking = false) }
                    }
                    continue
                }
                engine.vad.acceptWaveform(chunk)
                if (mode != CaptureMode.ENROLL) {
                    val speakingNow = engine.vad.isSpeechDetected()
                    if (speakingNow != lastSpeaking) {
                        lastSpeaking = speakingNow
                        HearingRuntime.update { it.copy(speaking = speakingNow) }
                    }
                    val speaking = engine.vad.isSpeechDetected()
                    synchronized(openSpeech) {
                        if (speaking) {
                            if (!openActive) {
                                openActive = true
                                openSpeech.clear()
                                openEmitted.set(0)
                            }
                            for (sample in chunk) openSpeech.add(sample)
                            val grown = openSpeech.size - openEmitted.get()
                            if (openSpeech.size >= SpeakerTurnSplit.MIN_PIECE_SAMPLES * 2 && grown >= SpeakerTurnSplit.HOP_SAMPLES && checkQueued.compareAndSet(false, true)) {
                                pending.put(PendingSegment.CHECK)
                            }
                        } else if (openActive && engine.vad.empty()) {
                            openActive = false
                        }
                    }
                }
                speechSamples += enqueueReady(engine, pending, openEmitted, trailingSilenceMs = SILENCE_MS)
                if (mode == CaptureMode.ENROLL) {
                    val progress = (speechSamples / 16_000f / 25f).coerceAtMost(1f)
                    HearingRuntime.update { it.copy(enrollmentProgress = progress) }
                }
                if (mode == CaptureMode.ENROLL && SystemClock.elapsedRealtime() - started >= 30_000L && speechSamples >= 20 * 16_000) {
                    break
                }
            }
            engine.vad.flush()
            enqueueReady(engine, pending, openEmitted, trailingSilenceMs = 0)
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
        openEmitted: AtomicInteger,
        trailingSilenceMs: Int,
    ): Int {
        var speechSamples = 0
        while (!engine.vad.empty()) {
            val segment = engine.vad.front()
            engine.vad.pop()
            val samples = segment.samples.copyOf()
            speechSamples += samples.size
            val speechEndedAt = SystemClock.elapsedRealtime() - trailingSilenceMs
            pending.put(PendingSegment(samples, speechEndedAt, alreadyEmitted = openEmitted.get()))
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
        openSpeech: ArrayList<Float>,
        openEmitted: AtomicInteger,
        checkQueued: AtomicBoolean,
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
            if (item.checkOpen) {
                val snapshot: FloatArray
                val emitted: Int
                synchronized(openSpeech) {
                    snapshot = FloatArray(openSpeech.size) { index -> openSpeech[index] }
                    emitted = openEmitted.get()
                }
                if (emitted < snapshot.size) {
                    val rest = snapshot.copyOfRange(emitted, snapshot.size)
                    val cut = engine.speakerCut(rest)
                    if (cut != null) {
                        val piece = rest.copyOfRange(0, cut)
                        nextId = publishPiece(engine, mode, piece, SystemClock.elapsedRealtime(), enroll, enrollAudio, nextId)
                        openEmitted.addAndGet(cut)
                        piece.fill(0f)
                    }
                    rest.fill(0f)
                }
                snapshot.fill(0f)
                checkQueued.set(false)
                continue
            }
            val samples = item.samples
            val skip = item.alreadyEmitted.coerceIn(0, samples.size)
            val rest = if (skip > 0 && samples.size - skip >= SpeakerTurnSplit.TAIL_SAMPLES) {
                samples.copyOfRange(skip, samples.size)
            } else if (skip > 0 && samples.size - skip < SpeakerTurnSplit.TAIL_SAMPLES) {
                FloatArray(0)
            } else {
                samples
            }
            val pieces = if (mode == CaptureMode.ENROLL || rest.isEmpty()) {
                if (rest.isEmpty()) emptyList() else listOf(rest)
            } else {
                engine.splitSpeakerTurns(rest)
            }
            var consumed = 0
            val total = pieces.sumOf { it.size }
            for (piece in pieces) {
                consumed += piece.size
                val tailMs = ((total - consumed) * 1000L) / 16_000L
                nextId = publishPiece(engine, mode, piece, item.speechEndedAt - tailMs, enroll, enrollAudio, nextId)
                piece.fill(0f)
            }
            samples.fill(0f)
            if (rest !== samples) rest.fill(0f)
        }
    }

    private fun publishPiece(
        engine: SherpaEngine,
        mode: CaptureMode,
        samples: FloatArray,
        speechEndedAt: Long,
        enroll: MutableList<FloatArray>,
        enrollAudio: MutableList<Float>,
        nextId: Int,
    ): Int {
        val duration = samples.size / 16_000f
        val text = engine.transcribe(samples)
        val latency = SystemClock.elapsedRealtime() - speechEndedAt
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
        val utterance = LiveUtterance(nextId, role, text.ifBlank { "…" }, duration, latency, similarity)
        HearingRuntime.update { current ->
            val kept = (current.utterances + utterance).takeLast(12)
            current.copy(
                utterances = kept,
                segments = current.segments + HeardSegment(role, text, duration, latency, similarity),
                status = "Идёт запись. Последняя реплика готова за $latency мс.",
            )
        }
        return nextId + 1
    }

    private data class PendingSegment(
        val samples: FloatArray,
        val speechEndedAt: Long,
        val end: Boolean = false,
        val checkOpen: Boolean = false,
        val alreadyEmitted: Int = 0,
    ) {
        companion object {
            val END = PendingSegment(FloatArray(0), 0L, end = true)
            val CHECK = PendingSegment(FloatArray(0), 0L, checkOpen = true)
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
        MediaRouteKeeper.keepMediaPlayback(manager)
        preferBuiltInMic(record, manager)
        return record
    }

    private fun keepBuiltInMic(record: AudioRecord) {
        val manager = getSystemService(AudioManager::class.java)
        MediaRouteKeeper.keepMediaPlayback(manager)
        preferBuiltInMic(record, manager)
    }

    private fun preferBuiltInMic(record: AudioRecord, manager: AudioManager) {
        val builtIn = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtIn != null) {
            record.preferredDevice = builtIn
        }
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
        private const val SILENCE_MS = 220
    }
}
